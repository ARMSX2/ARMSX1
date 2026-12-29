import SwiftUI
import UIKit

/// Box art, as ArmSX1 on Android finds it (core/Ps1Covers.kt, Ps1CoverIdentity.kt):
///  1. an image next to the disc with the same name (`Game.jpg` / `.png`) always wins;
///  2. otherwise the psx-covers project's cover for the disc serial, flat scan or 3D case;
///  3. otherwise the caller draws a placeholder.
/// Serials are read once per file and remembered; downloaded covers are kept in Caches/Covers.
actor CoverStore {
    static let shared = CoverStore()
    private static let base = "https://raw.githubusercontent.com/xlenore/psx-covers/main/covers"
    private var serials: [String: String] = UserDefaults.standard.dictionary(forKey: "coverSerials") as? [String: String] ?? [:]
    private var images: [String: UIImage] = [:]
    private var failed: Set<String> = []
    /// Covers already loaded, by game: a view can show one on its first frame instead of a flash of placeholder.
    private static let ready = NSCache<NSString, UIImage>()
    static func loaded(_ key: String) -> UIImage? { ready.object(forKey: key as NSString) }
    static func remember(_ image: UIImage, _ key: String) { ready.setObject(image, forKey: key as NSString) }
    private let folder: URL = {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        let url = caches.appendingPathComponent("Covers", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }()

    /// The disc serial, "" when the disc has none (a homebrew EXE, an unreadable image).
    func serial(for game: URL) -> String {
        let key = Self.key(game)
        if let known = serials[key] { return known }
        let found = EmulatorHost.serialOfDisc(game.path) ?? ""
        serials[key] = found
        UserDefaults.standard.set(serials, forKey: "coverSerials")
        return found
    }

    func cover(for game: URL, threeD: Bool) async -> UIImage? {
        if let own = sibling(of: game) { return own }
        let serial = serial(for: game)
        guard !serial.isEmpty else { return nil }
        let order = threeD ? [("3d", "png"), ("default", "jpg")] : [("default", "jpg"), ("3d", "png")]
        for (style, ext) in order {
            let name = "\(style)-\(serial).\(ext)"
            if let image = images[name] { return image }
            let file = folder.appendingPathComponent(name)
            if let data = try? Data(contentsOf: file), let image = UIImage(data: data) { images[name] = image; return image }
            if failed.contains(name) { continue }
            guard let url = URL(string: "\(Self.base)/\(style)/\(serial).\(ext)") else { continue }
            do {
                let (data, response) = try await URLSession.shared.data(from: url)
                guard (response as? HTTPURLResponse)?.statusCode == 200, let image = UIImage(data: data) else { failed.insert(name); continue }
                try? data.write(to: file, options: .atomic)
                images[name] = image
                return image
            } catch {
                continue   // offline: try again next time
            }
        }
        return nil
    }

    private func sibling(of game: URL) -> UIImage? {
        let stem = game.deletingPathExtension()
        for ext in ["jpg", "jpeg", "png", "webp"] {
            let candidate = stem.appendingPathExtension(ext)
            if let image = images[candidate.path] { return image }
            if let image = UIImage(contentsOfFile: candidate.path) { images[candidate.path] = image; return image }
        }
        return nil
    }

    /// Path plus size and date, so a replaced file is identified again.
    private static func key(_ url: URL) -> String {
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
        return "\(url.lastPathComponent)|\(values?.fileSize ?? 0)|\(Int(values?.contentModificationDate?.timeIntervalSince1970 ?? 0))"
    }
}

/// Flag for the region a serial belongs to.
func regionFlag(_ serial: String) -> String? {
    let prefix = serial.prefix(4).uppercased()
    if ["SCUS", "SLUS", "PAPX"].contains(prefix) { return "🇺🇸" }
    if ["SCES", "SLES", "SCED"].contains(prefix) { return "🇪🇺" }
    if ["SCPS", "SLPS", "SLPM", "SIPS", "SCPM"].contains(prefix) { return "🇯🇵" }
    return nil
}

/// A game's box art, or the gradient placeholder with its title (HomeScreen.GameCover/CoverPlaceholder).
struct CoverView: View {
    let game: Game
    var cornerRadius: CGFloat = 12
    var showPlaceholderText = true
    @AppStorage("cover3D") private var threeD = false
    /// The cover found, and the game and style it is of: the view may be given another game before that one's is ready.
    @State private var found: (key: String, image: UIImage?)?
    @State private var serial = ""

    private var key: String { "\(game.id)|\(threeD)" }

    var body: some View {
        ZStack {
            if let image = found?.key == key ? found?.image : CoverStore.loaded(key) {
                Image(uiImage: image).resizable().interpolation(.medium).aspectRatio(contentMode: .fit)
            } else {
                LinearGradient(colors: [Arms.primaryContainer, Arms.surfaceRaised], startPoint: .topLeading, endPoint: .bottomTrailing)
                if showPlaceholderText {
                    VStack(spacing: 3) {
                        Text(game.name).font(.system(size: 13, weight: .bold)).multilineTextAlignment(.center).lineLimit(4)
                            .foregroundColor(Arms.text)
                        if !serial.isEmpty {
                            Text(serial).font(.system(size: 10)).foregroundColor(Arms.text.opacity(0.66)).lineLimit(1)
                        }
                    }
                    .padding(8)
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
        .task(id: key) {
            let key = key
            serial = await CoverStore.shared.serial(for: game.url)
            let image = await CoverStore.shared.cover(for: game.url, threeD: threeD)
            guard !Task.isCancelled else { return }
            if let image { CoverStore.remember(image, key) }
            found = (key, image)
        }
    }
}
