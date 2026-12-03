import SwiftUI
import UniformTypeIdentifiers

/// The game library, laid out like ArmSX1 on Android (ui/home/HomeScreen.kt): the wave backdrop, a
/// rounded top bar, search, Recently Played, then every game as box art in a grid or a list.
struct LibraryView: View {
    @EnvironmentObject private var library: GameLibrary
    @State private var pickingGames = false
    @State private var pickingBIOS = false
    @State private var playing: Game?
    @State private var frontendReturn: URL?
    @State private var logs: [URL] = []
    @State private var crashedLog: URL?
    @State private var showingLogs = false
    @State private var showingControls = false
    @State private var confirmClearRecents = false
    @State private var query = ""
    @Environment(\.horizontalSizeClass) private var sizeClass
    @AppStorage("libraryLayout") private var layout = "grid"     // grid | list
    @AppStorage("librarySort") private var sort = "name"         // name | recent
    @AppStorage("cover3D") private var threeD = false
    @AppStorage("gridNames") private var showNames = true

    private var visibleGames: [Game] {
        var games = library.games
        if !query.isEmpty { games = games.filter { $0.name.localizedCaseInsensitiveContains(query) } }
        if sort == "recent" {
            games.sort { (library.lastPlayed[$0.id] ?? 0) > (library.lastPlayed[$1.id] ?? 0) }
        }
        return games
    }

    var body: some View {
        ZStack {
            Arms.background.ignoresSafeArea()
            WaveBackground().ignoresSafeArea()
            // Readability scrim, light at the top where the toolbar sits (HomeScreen's scrimTop/Bottom).
            LinearGradient(colors: [Arms.background.opacity(0.06), Arms.background.opacity(0.20)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    topBar
                    if library.biosFiles.isEmpty { biosBanner }
                    searchField
                    if query.isEmpty && !library.recentGames.isEmpty { recents }
                    if visibleGames.isEmpty { emptyState }
                    else if layout == "list" {
                        LazyVStack(spacing: 10) {
                            ForEach(visibleGames) { game in GameListCard(game: game, play: launch).contextMenu { menu(for: game) } }
                        }
                    } else {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 9)], spacing: 12) {
                            ForEach(visibleGames) { game in
                                GameGridCard(game: game, showName: showNames, play: launch).contextMenu { menu(for: game) }
                            }
                        }
                    }
                }
                .padding(.horizontal, 8)
                .padding(.bottom, 16)
            }
            .refreshable { library.refresh() }
            if library.importing {
                ProgressView("Importing…")
                    .padding(24)
                    .background(RoundedRectangle(cornerRadius: 18).fill(Arms.surface))
                    .foregroundColor(Arms.text)
            }
        }
        .preferredColorScheme(.dark)
        .tint(Arms.primary)
        .sheet(isPresented: $pickingGames) {
            DocumentPicker(types: [.item], multiple: true) { library.importFiles($0, asBIOS: false) }
        }
        .sheet(isPresented: $pickingBIOS) {
            DocumentPicker(types: [.item], multiple: false) { library.importFiles($0, asBIOS: true) }
        }
        .sheet(isPresented: $showingLogs) { LogsView(logs: logs, bios: library.biosFiles) }
        .sheet(isPresented: $showingControls) {
            NavigationView {
                InputSettingsView().toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showingControls = false } } }
            }
        }
        .onOpenURL { handleFrontendURL($0) }
        .fullScreenCover(item: $playing, onDismiss: returnToFrontend) { game in
            GameView(game: game).environmentObject(library)
        }
        .alert(library.message ?? "", isPresented: Binding(get: { library.message != nil }, set: { if !$0 { library.message = nil } })) {
            Button("OK", role: .cancel) {}
        }
        .confirmationDialog("Clear Recently Played?", isPresented: $confirmClearRecents, titleVisibility: .visible) {
            Button("Clear All", role: .destructive) { library.clearRecents() }
        }
        .onAppear {
            library.refresh()
            logs = AppLog.allFiles()
            crashedLog = AppLog.unfinishedPreviousLog()
        }
        .onChange(of: playing) { game in
            if game == nil { logs = AppLog.allFiles() }
        }
        .sheet(item: Binding(get: { crashedLog.map(CrashReport.init) }, set: { if $0 == nil { crashedLog = nil } })) { report in
            CrashReportView(report: report) { crashedLog = nil }
        }
    }

    private func handleFrontendURL(_ url: URL) {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "armsx1", parts.host?.lowercased() == "launch" else { return }
        guard playing == nil else { return }
        let items = parts.queryItems ?? []
        guard let filename = items.first(where: { $0.name == "game" })?.value,
              !filename.isEmpty, !filename.contains("/"), !filename.contains("\\") else {
            library.message = "Frontend launch requires an imported game filename."
            return
        }
        library.refresh()
        let matches = library.games.filter { $0.url.lastPathComponent == filename }
        guard matches.count == 1, let game = matches.first else {
            library.message = "Frontend launch: game not found or filename is ambiguous."
            return
        }
        guard !library.biosFiles.isEmpty else { library.message = "Import a PlayStation BIOS before launching from a frontend."; return }
        frontendReturn = nil
        if let value = items.first(where: { $0.name == "return" })?.value,
           let callback = URL(string: value), let scheme = callback.scheme?.lowercased(),
           !["armsx1", "file", "http", "https", "tel", "sms", "mailto", "facetime", "itms-services", "itms-apps"].contains(scheme) {
            frontendReturn = callback
        }
        launch(game)
    }

    private func returnToFrontend() {
        guard let callback = frontendReturn else { return }
        frontendReturn = nil
        UIApplication.shared.open(callback)
    }

    private func launch(_ game: Game) {
        guard !library.biosFiles.isEmpty else { pickingBIOS = true; return }
        library.markPlayed(game)
        playing = game
    }

    @ViewBuilder private func menu(for game: Game) -> some View {
        Button { launch(game) } label: { Label("Play", systemImage: "play.fill") }
        Button {
            var components = URLComponents()
            components.scheme = "armsx1"
            components.host = "launch"
            components.queryItems = [URLQueryItem(name: "game", value: game.url.lastPathComponent)]
            if let url = components.url { UIPasteboard.general.string = url.absoluteString }
        } label: { Label("Copy frontend launch URL", systemImage: "link") }
        Button(role: .destructive) { library.delete(game) } label: { Label("Delete", systemImage: "trash") }
    }

    // MARK: top bar (ArmsComponents.ArmsTopBar)

    private var topBar: some View {
        HStack(spacing: 12) {
            Menu {
                Button { pickingGames = true } label: { Label("Import Games…", systemImage: "square.and.arrow.down") }
                Button { pickingBIOS = true } label: { Label("Import BIOS…", systemImage: "cpu") }
                Button { showingControls = true } label: { Label("Controls & Hotkeys", systemImage: "gamecontroller") }
                Button { showingLogs = true } label: { Label("Logs and BIOS", systemImage: "doc.text") }
            } label: { RoundAction(glyph: "☰", framed: true, size: 44) }
            VStack(alignment: .leading, spacing: 1) {
                Text("Library").font(.system(size: 22, weight: .bold)).foregroundColor(Arms.text).lineLimit(1)
                Text("Total games: \(library.games.count)").font(.system(size: 12)).foregroundColor(Arms.textMuted).lineLimit(1)
            }
            .layoutPriority(1)
            Spacer(minLength: 4)
            // Narrow screens (an iPhone in portrait) keep the room for the title, as Android's compact bar does.
            if sizeClass != .compact { StatusCluster() }
            Button { library.refresh() } label: { RoundAction(glyph: "↻") }
            Button { layout = layout == "grid" ? "list" : "grid" } label: { RoundAction(glyph: layout == "grid" ? "☷" : "▦") }
            Menu {
                Picker("Sort", selection: $sort) {
                    Text("Sort by name").tag("name")
                    Text("Sort by recently played").tag("recent")
                }
                Toggle("3D covers", isOn: $threeD)
                Toggle("Names under covers", isOn: $showNames)
                Divider()
                Button { pickingGames = true } label: { Label("Import Games…", systemImage: "plus") }
            } label: { RoundAction(glyph: "⋮") }
        }
        .padding(10)
        .background(RoundedRectangle(cornerRadius: 26).fill(Arms.surface).shadow(color: .black.opacity(0.35), radius: 5, y: 2))
        .overlay(RoundedRectangle(cornerRadius: 26).stroke(Arms.outline.opacity(0.38), lineWidth: 1))
        .padding(.top, 4)
    }

    private var searchField: some View {
        HStack(spacing: 12) {
            Text("⌕").font(.system(size: 21, weight: .bold)).foregroundColor(Arms.text)
            TextField("", text: $query, prompt: Text("Search games…").foregroundColor(Arms.textMuted))
                .font(.system(size: 16))
                .foregroundColor(Arms.text)
                .textInputAutocapitalization(.never)
                .disableAutocorrection(true)
            if !query.isEmpty {
                Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundColor(Arms.textMuted) }
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 56)
        .background(RoundedRectangle(cornerRadius: 18).fill(Arms.surfaceRaised))
    }

    private var recents: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 10) {
                SectionTitle(title: "Recently Played")
                Button { confirmClearRecents = true } label: {
                    Text("Clear All").font(.system(size: 12, weight: .medium)).foregroundColor(Arms.textMuted)
                        .padding(.horizontal, 12).padding(.vertical, 5)
                        .background(RoundedRectangle(cornerRadius: 12).fill(Arms.surfaceRaised.opacity(0.7)))
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 10) {
                    ForEach(library.recentGames) { game in
                        Button { launch(game) } label: {
                            VStack(alignment: .leading, spacing: 5) {
                                CoverView(game: game)
                                    .frame(width: 102, height: 102)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Arms.outline.opacity(0.42), lineWidth: 1))
                                Text(game.name).font(.system(size: 12, weight: .medium)).foregroundColor(Arms.text).lineLimit(1)
                            }
                            .frame(width: 102)
                        }
                        .buttonStyle(.plain)
                        .contextMenu { menu(for: game) }
                    }
                }
                .padding(.horizontal, 8)
            }
            .padding(.horizontal, -8)
            Rectangle().fill(Arms.outline.opacity(0.34)).frame(height: 1).padding(.vertical, 8)
        }
    }

    private var biosBanner: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Import a PlayStation BIOS").font(.headline).foregroundColor(Arms.text)
            Text("ArmSX1 needs a BIOS from your own console, such as SCPH1001.BIN (US), SCPH5502.BIN (Europe) or SCPH5500.BIN (Japan).")
                .font(.subheadline).foregroundColor(Arms.textMuted)
            Button("Choose BIOS File…") { pickingBIOS = true }.buttonStyle(.borderedProminent)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 28).fill(Arms.surface))
        .overlay(RoundedRectangle(cornerRadius: 28).stroke(Arms.outline.opacity(0.64), lineWidth: 1))
    }

    private var emptyState: some View {
        VStack(spacing: 10) {
            Text(query.isEmpty ? "No games yet" : "No games match “\(query)”").font(.headline).foregroundColor(Arms.text)
            if query.isEmpty {
                Text("Tap ☰ › Import Games to add CHD, CUE/BIN, PBP, ISO or M3U files, or copy them into the ArmSX1 › Games folder in the Files app.")
                    .font(.subheadline).foregroundColor(Arms.textMuted).multilineTextAlignment(.center)
                Button("Import Games…") { pickingGames = true }.buttonStyle(.borderedProminent)
            }
        }
        .padding(24)
        .frame(maxWidth: .infinity)
        .background(RoundedRectangle(cornerRadius: 28).fill(Arms.surface.opacity(0.9)))
    }
}

/// Box art with the title under it (HomeScreen.GameGridCard).
struct GameGridCard: View {
    let game: Game
    let showName: Bool
    let play: (Game) -> Void
    var body: some View {
        Button { play(game) } label: {
            VStack(alignment: .leading, spacing: 4) {
                CoverView(game: game)
                    .aspectRatio(1, contentMode: .fit)
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Arms.outline.opacity(0.42), lineWidth: 1))
                if showName {
                    Text(game.name).font(.system(size: 11, weight: .medium)).foregroundColor(Arms.text).lineLimit(1).padding(.horizontal, 2)
                }
            }
        }
        .buttonStyle(.plain)
    }
}

/// A row with small box art, title, format and region (HomeScreen.GameListCard).
struct GameListCard: View {
    let game: Game
    let play: (Game) -> Void
    @State private var serial = ""
    var body: some View {
        Button { play(game) } label: {
            HStack(spacing: 12) {
                CoverView(game: game, showPlaceholderText: false).frame(width: 54, height: 54)
                VStack(alignment: .leading, spacing: 5) {
                    Text(game.name).font(.system(size: 14, weight: .medium)).foregroundColor(Arms.text).lineLimit(1)
                    HStack(spacing: 5) {
                        StatusChip(text: game.format)
                        if let flag = regionFlag(serial) { Text(flag).font(.system(size: 13)) }
                        if !serial.isEmpty { Text(serial).font(.system(size: 11)).foregroundColor(Arms.textMuted) }
                    }
                }
                Spacer()
                Text("▶").foregroundColor(Arms.primary).padding(10)
            }
            .padding(7)
            .background(RoundedRectangle(cornerRadius: 15).fill(Arms.surface.opacity(0.92)))
            .overlay(RoundedRectangle(cornerRadius: 15).stroke(Arms.outline.opacity(0.42), lineWidth: 1))
        }
        .buttonStyle(.plain)
        .task(id: game.id) { serial = await CoverStore.shared.serial(for: game.url) }
    }
}

/// Clock and battery beside the toolbar buttons (common/LibraryStatusCluster).
struct StatusCluster: View {
    @State private var battery: Float = UIDevice.current.batteryLevel
    var body: some View {
        TimelineView(.periodic(from: .now, by: 30)) { timeline in
            VStack(alignment: .trailing, spacing: 1) {
                Text(timeline.date, style: .time).font(.system(size: 12, weight: .semibold)).foregroundColor(Arms.text)
                if battery >= 0 {
                    Text("\(Int(battery * 100))%").font(.system(size: 11)).foregroundColor(Arms.textMuted)
                }
            }
            .onAppear {
                UIDevice.current.isBatteryMonitoringEnabled = true
                battery = UIDevice.current.batteryLevel
            }
            .onChange(of: timeline.date) { _ in battery = UIDevice.current.batteryLevel }
        }
    }
}

/// Recent session logs and the installed BIOS files.
struct LogsView: View {
    let logs: [URL]
    let bios: [String]
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationView {
            List {
                Section(header: Text("Logs"), footer: Text("One log per game session. Share one when reporting a bug.")) {
                    if logs.isEmpty { Text("No logs yet").foregroundColor(.secondary) }
                    ForEach(logs.prefix(20), id: \.self) { url in
                        ShareLink(item: url) { Label(url.deletingPathExtension().lastPathComponent, systemImage: "doc.text").font(.footnote) }
                    }
                }
                Section(header: Text("BIOS")) {
                    if bios.isEmpty { Text("No BIOS imported").foregroundColor(.secondary) }
                    ForEach(bios, id: \.self) { Text($0).font(.footnote) }
                }
            }
            .navigationTitle("Logs and BIOS")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

struct CrashReport: Identifiable {
    let url: URL
    var id: URL { url }
}

struct CrashReportView: View {
    let report: CrashReport
    let done: () -> Void
    var body: some View {
        NavigationView {
            VStack(spacing: 20) {
                Image(systemName: "exclamationmark.triangle").font(.system(size: 44)).foregroundColor(.orange)
                Text("The last game session ended unexpectedly").font(.headline)
                Text("ArmSX1 crashed, froze or was closed by iOS. Its log says what was happening; share it to report the problem.")
                    .multilineTextAlignment(.center).foregroundColor(.secondary)
                ShareLink(item: report.url) { Label("Share Log", systemImage: "square.and.arrow.up") }
                    .buttonStyle(.borderedProminent)
            }
            .padding()
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: done) } }
        }
    }
}

/// UIKit's document picker, copying out of iCloud/Files providers before the app reads the files.
struct DocumentPicker: UIViewControllerRepresentable {
    let types: [UTType]
    let multiple: Bool
    let picked: ([URL]) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.allowsMultipleSelection = multiple
        picker.delegate = context.coordinator
        return picker
    }
    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(picked: picked) }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let picked: ([URL]) -> Void
        init(picked: @escaping ([URL]) -> Void) { self.picked = picked }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { picked(urls) }
    }
}
