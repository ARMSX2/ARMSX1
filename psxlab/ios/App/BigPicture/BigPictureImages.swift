import ImageIO
import SwiftUI
import UIKit

/// One kind of LaunchBox Games Database picture for PS1 games, looked up through an index in the app (the same files as
/// Android's, core/Ps1Logos.kt), so a game is matched by title even when its file name differs from the dump name, and
/// nothing is asked for games LaunchBox has no picture of. The pictures are downloaded when first shown and kept.
final class LaunchBoxIndex: ObservableObject {
    /// Game logos, for about nine in ten PS1 games.
    static let logos = LaunchBoxIndex("ps1-logos")
    /// Pictures of each game's disc.
    static let discs = LaunchBoxIndex("ps1-discs")

    private let file: String
    /// Match key -> the game's pictures as "<LaunchBox file>:<region>", most widely useful first.
    @Published private var entries: [String: [String]]?
    private var loading = false
    private var found: [String: URL?] = [:]

    private init(_ file: String) { self.file = file }

    var isReady: Bool { entries != nil }

    /// Reads the index, once, off the main thread.
    func preload() {
        guard entries == nil, !loading else { return }
        loading = true
        let file = file
        DispatchQueue.global(qos: .userInitiated).async {
            var list: [String: [String]] = [:]
            if let url = Bundle.main.url(forResource: file, withExtension: "tsv"), let text = try? String(contentsOf: url, encoding: .utf8) {
                for line in text.split(whereSeparator: \.isNewline) where !line.hasPrefix("#") {
                    guard let tab = line.firstIndex(of: "\t") else { continue }
                    list[String(line[..<tab])] = line[line.index(after: tab)...].split(separator: "|").map(String.init)
                }
            }
            AppLog.write("\(file): \(list.count) games")
            DispatchQueue.main.async { self.entries = list }
        }
    }

    /// The picture for a game, or nil when it has none or the index is still being read. The one from the game's own
    /// region (the first tag in its dump name, "(USA)", "(Japan)") is preferred.
    func url(for game: Game) -> URL? {
        guard let entries else { return nil }
        if let known = found[game.id] { return known }
        let result = Self.pick(from: entries[Self.key(game.name)] ?? [], for: game.name)
        found[game.id] = .some(result)
        return result
    }

    private static func pick(from entries: [String], for name: String) -> URL? {
        let pictures = entries.map { entry -> (file: String, region: String) in
            let parts = entry.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
            return (String(parts[0]), parts.count > 1 ? String(parts[1]) : "")
        }
        var wanted: [String] = []
        if let open = name.firstIndex(of: "("), let close = name[open...].firstIndex(of: ")") {
            for tag in name[name.index(after: open)..<close].split(separator: ",").map({ $0.trimmingCharacters(in: .whitespaces) }) {
                // Dump names say "USA", "Europe", "Japan"; LaunchBox says "North America" and also names single countries.
                switch tag {
                case "USA", "Canada": wanted += ["North America", "United States", "Canada"]
                case "UK": wanted += ["United Kingdom", "Europe"]
                default: wanted.append(tag)
                }
            }
        }
        guard let picture = pictures.first(where: { wanted.contains($0.region) }) ?? pictures.first else { return nil }
        return URL(string: "https://images.launchbox-app.com/" + picture.file)
    }

    /// The index's match key: the title without bracketed tags, a ", The" moved to the front, "&" as "and", and only
    /// letters and digits left. It must stay the same as the tool that builds the index.
    static func key(_ name: String) -> String {
        var title = name.replacingOccurrences(of: #"\s*[(\[][^)\]]*[)\]]"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        title = title.replacingOccurrences(of: #"^(.*?),\s*(the|a|an)(\s*-\s*.*|\s*:\s*.*)?$"#, with: "$2 $1$3", options: .regularExpression)
        title = title.replacingOccurrences(of: "&", with: " and ")
        return String(title.unicodeScalars.filter { ("a"..."z").contains($0) || ("0"..."9").contains($0) })
    }
}

/// Downloads LaunchBox pictures, shrinks them to the size shown (logos are up to 0.7 MB, discs about 3 MB) and keeps
/// them in memory and in Caches/LaunchBox.
actor LaunchBoxImages {
    static let shared = LaunchBoxImages()
    private static let memory = NSCache<NSURL, UIImage>()
    private var running: [URL: Task<UIImage?, Never>] = [:]
    private let folder: URL = {
        let url = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("LaunchBox", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }()

    /// A picture that is already in memory, for the very first frame.
    static func ready(_ url: URL) -> UIImage? { memory.object(forKey: url as NSURL) }

    func image(_ url: URL, pixels: Int) async -> UIImage? {
        if let image = Self.ready(url) { return image }
        if let task = running[url] { return await task.value }
        let file = folder.appendingPathComponent(url.lastPathComponent)
        let task = Task.detached(priority: .utility) { () -> UIImage? in
            if let data = try? Data(contentsOf: file), let image = UIImage(data: data) { return image }
            guard let (data, response) = try? await URLSession.shared.data(from: url),
                  (response as? HTTPURLResponse)?.statusCode == 200, let image = Self.shrink(data, to: pixels) else { return nil }
            try? image.pngData()?.write(to: file, options: .atomic)
            return image
        }
        running[url] = task
        let image = await task.value
        running[url] = nil
        if let image { Self.memory.setObject(image, forKey: url as NSURL) }
        return image
    }

    private static func shrink(_ data: Data, to pixels: Int) -> UIImage? {
        let options = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                       kCGImageSourceThumbnailMaxPixelSize: pixels] as [CFString: Any]
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// A LaunchBox picture once it has arrived, and something else until then (or for good, when there is none).
struct LaunchBoxPicture<Picture: View, Waiting: View>: View {
    let url: URL?
    let disc: Bool
    @ViewBuilder let picture: (UIImage) -> Picture
    @ViewBuilder let waiting: () -> Waiting
    @State private var loaded: UIImage?
    @State private var loadedURL: URL?

    var body: some View {
        let image = url.flatMap { LaunchBoxImages.ready($0) ?? (loadedURL == $0 ? loaded : nil) }
        ZStack {
            if let image { picture(image) } else { waiting() }
        }
        .task(id: url) {
            guard let url, LaunchBoxImages.ready(url) == nil else { return }
            let image = await LaunchBoxImages.shared.image(url, pixels: disc ? 600 : 1000)
            guard !Task.isCancelled else { return }
            loaded = image
            loadedURL = url
        }
    }
}
