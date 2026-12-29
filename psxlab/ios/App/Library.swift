import Foundation
import SwiftUI
import UniformTypeIdentifiers

/// A playable disc image in Documents/Games.
struct Game: Identifiable, Hashable {
    let url: URL
    var id: String { url.path }
    /// The game's place in the full list: Recently Played shows some of the same games, under their own ids.
    var listID: String { "library:" + url.path }
    var name: String { url.deletingPathExtension().lastPathComponent }
    var format: String { url.pathExtension.uppercased() }
}

/// The app's folders (visible in the Files app under "On My iPhone > ArmSX1"; on the Apple TV, filled from the
/// Add Files page) and the game list.
@MainActor
final class GameLibrary: ObservableObject {
    @Published private(set) var games: [Game] = []
    @Published private(set) var biosFiles: [String] = []
    @Published var importing = false
    @Published var message: String?
    /// When each game was last started (path -> seconds since 1970), for Recently Played.
    @Published private(set) var lastPlayed: [String: Double] = UserDefaults.standard.dictionary(forKey: "lastPlayed") as? [String: Double] ?? [:]

    /// Up to ten most recently played games that are still in the library, newest first.
    var recentGames: [Game] {
        games.filter { lastPlayed[$0.id] != nil }.sorted { lastPlayed[$0.id]! > lastPlayed[$1.id]! }.prefix(10).map { $0 }
    }

    func markPlayed(_ game: Game) {
        lastPlayed[game.id] = Date().timeIntervalSince1970
        UserDefaults.standard.set(lastPlayed, forKey: "lastPlayed")
    }

    func clearRecents() {
        lastPlayed = [:]
        UserDefaults.standard.set(lastPlayed, forKey: "lastPlayed")
    }

    let documents: URL
    var logsFolder: URL { documents.appendingPathComponent("Logs", isDirectory: true) }
    var gamesFolder: URL { documents.appendingPathComponent("Games", isDirectory: true) }
    var biosFolder: URL { documents.appendingPathComponent("BIOS", isDirectory: true) }
    var savesFolder: URL { documents.appendingPathComponent("Saves", isDirectory: true) }

    static let discExtensions: Set<String> = ["chd", "cue", "iso", "bin", "img", "pbp", "m3u"]

    /// A disc's name without its "(Disc 2)" / "[Disc 1]" / "(CD 1)" part, lower case, for matching discs to their playlist.
    static func gameName(_ name: String) -> String {
        let stripped = name.replacingOccurrences(of: #"\s*[\(\[]\s*(disc|disk|cd)\s*\d+(\s*of\s*\d+)?\s*[\)\]]"#,
                                                 with: "", options: [.regularExpression, .caseInsensitive])
        return stripped.split(whereSeparator: \.isWhitespace).joined(separator: " ").lowercased()
    }

    /// The same file however iOS spells its folder (/private/var or /var), ignoring case.
    static func identity(_ url: URL) -> String { url.resolvingSymlinksInPath().standardizedFileURL.path.lowercased() }

    init() {
        documents = Platform.dataFolder
        for folder in [gamesFolder, biosFolder, savesFolder] {
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        }
        refresh()
    }

    func refresh() {
        let manager = FileManager.default
        var found: [URL] = []
        if let walker = manager.enumerator(at: gamesFolder, includingPropertiesForKeys: nil) {
            for case let url as URL in walker where Self.discExtensions.contains(url.pathExtension.lowercased()) {
                found.append(url)
            }
        }
        // A .bin listed by a .cue is part of that game, not a game of its own.
        let cueTracks = Set(found.filter { $0.pathExtension.lowercased() == "cue" }.flatMap(Self.tracks(of:)).map { Self.identity(URL(fileURLWithPath: $0)) })
        // A multi-disc game is shown once, as its .m3u playlist: hide every disc the playlist lists, and any
        // disc in the playlist's folder whose name matches the playlist's apart from "(Disc N)".
        let playlists = found.filter { $0.pathExtension.lowercased() == "m3u" }
        let playlistDiscs = Set(playlists.flatMap { EmulatorHost.discs(inPlaylist: $0.path) }.map { Self.identity(URL(fileURLWithPath: $0)) })
        let playlistNames = Set(playlists.map { Self.identity($0.deletingLastPathComponent()) + "/" + Self.gameName($0.deletingPathExtension().lastPathComponent) })
        func partOfPlaylist(_ url: URL) -> Bool {
            guard url.pathExtension.lowercased() != "m3u" else { return false }
            if playlistDiscs.contains(Self.identity(url)) { return true }
            return playlistNames.contains(Self.identity(url.deletingLastPathComponent()) + "/" + Self.gameName(url.deletingPathExtension().lastPathComponent))
        }
        games = found
            .filter { !($0.pathExtension.lowercased() == "bin" && cueTracks.contains(Self.identity($0))) }
            .filter { !partOfPlaylist($0) }
            .map(Game.init(url:))
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
        biosFiles = ((try? manager.contentsOfDirectory(atPath: biosFolder.path)) ?? [])
            .filter { name in
                let size = (try? manager.attributesOfItem(atPath: biosFolder.appendingPathComponent(name).path)[.size] as? NSNumber)?.intValue
                return size == 512 * 1024
            }
            .sorted()
    }

    private static func tracks(of cue: URL) -> [String] {
        guard let text = (try? String(contentsOf: cue, encoding: .utf8)) ?? (try? String(contentsOf: cue, encoding: .isoLatin1)) else { return [] }
        return text.split(whereSeparator: \.isNewline).compactMap { line -> String? in
            let row = line.trimmingCharacters(in: .whitespaces)
            guard row.uppercased().hasPrefix("FILE") else { return nil }
            let name: String
            if let open = row.firstIndex(of: "\""), let close = row[row.index(after: open)...].firstIndex(of: "\"") {
                name = String(row[row.index(after: open)..<close])
            } else {
                let parts = row.split(separator: " ")
                guard parts.count >= 2 else { return nil }
                name = String(parts[1])
            }
            return cue.deletingLastPathComponent().appendingPathComponent(name.replacingOccurrences(of: "\\", with: "/")).standardizedFileURL.path
        }
    }

    /// Copies picked files into the app (games into Games, 512 KiB files into BIOS).
    func importFiles(_ urls: [URL], asBIOS: Bool) {
        importing = true
        let games = gamesFolder, bios = biosFolder
        Task.detached(priority: .userInitiated) {
            var copiedCount = 0, failedNames: [String] = []
            for url in urls {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                let destination = (asBIOS ? bios : games).appendingPathComponent(url.lastPathComponent)
                do {
                    if FileManager.default.fileExists(atPath: destination.path) { try FileManager.default.removeItem(at: destination) }
                    try FileManager.default.copyItem(at: url, to: destination)
                    copiedCount += 1
                } catch {
                    failedNames.append(url.lastPathComponent)
                }
            }
            let copied = copiedCount, failed = failedNames
            await MainActor.run {
                self.importing = false
                self.refresh()
                if !failed.isEmpty {
                    self.message = "Could not import: " + failed.joined(separator: ", ")
                } else if asBIOS && self.biosFiles.isEmpty {
                    self.message = "That file is not a 512 KB PlayStation BIOS."
                } else if copied > 0 {
                    self.message = asBIOS ? "BIOS imported." : "Imported \(copied) file\(copied == 1 ? "" : "s")."
                }
            }
        }
    }

    func delete(_ game: Game) {
        try? FileManager.default.removeItem(at: game.url)
        if game.url.pathExtension.lowercased() == "cue" {
            for track in Self.tracks(of: game.url) { try? FileManager.default.removeItem(atPath: track) }
        }
        refresh()
    }
}
