import SwiftUI
import UniformTypeIdentifiers

struct LibraryView: View {
    @EnvironmentObject private var library: GameLibrary
    @State private var pickingGames = false
    @State private var pickingBIOS = false
    @State private var playing: Game?
    @State private var logs: [URL] = []
    @State private var crashedLog: URL?

    var body: some View {
        NavigationView {
            List {
                if library.biosFiles.isEmpty {
                    Section {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Import a PlayStation BIOS")
                                .font(.headline)
                            Text("ArmSX1 needs a BIOS from your own console, such as SCPH1001.BIN (US), SCPH5502.BIN (Europe) or SCPH5500.BIN (Japan).")
                                .font(.subheadline)
                                .foregroundColor(.secondary)
                            Button("Choose BIOS File…") { pickingBIOS = true }
                                .buttonStyle(.borderedProminent)
                        }
                        .padding(.vertical, 6)
                    }
                }
                Section(header: Text("Games")) {
                    if library.games.isEmpty {
                        Text("No games yet. Tap + to import CHD, CUE/BIN or ISO files, or copy them into the ArmSX1 › Games folder in the Files app.")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                    }
                    ForEach(library.games) { game in
                        Button {
                            playing = game
                        } label: {
                            HStack {
                                Image(systemName: "opticaldisc")
                                    .foregroundColor(.accentColor)
                                VStack(alignment: .leading) {
                                    Text(game.name).foregroundColor(.primary)
                                    Text(game.format).font(.caption).foregroundColor(.secondary)
                                }
                            }
                        }
                        .disabled(library.biosFiles.isEmpty)
                    }
                    .onDelete { offsets in
                        for index in offsets { library.delete(library.games[index]) }
                    }
                }
                if !logs.isEmpty {
                    Section(header: Text("Logs"), footer: Text("One log per game session. Share one when reporting a bug.")) {
                        ForEach(logs.prefix(5), id: \.self) { url in
                            ShareLink(item: url) {
                                Label(url.deletingPathExtension().lastPathComponent, systemImage: "doc.text")
                                    .font(.footnote)
                            }
                        }
                    }
                }
                if !library.biosFiles.isEmpty {
                    Section(header: Text("BIOS")) {
                        ForEach(library.biosFiles, id: \.self) { Text($0).font(.footnote) }
                        Button("Add Another BIOS…") { pickingBIOS = true }
                    }
                }
            }
            .navigationTitle("ArmSX1")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { pickingGames = true } label: { Image(systemName: "plus") }
                }
                ToolbarItem(placement: .navigationBarLeading) {
                    Button { library.refresh() } label: { Image(systemName: "arrow.clockwise") }
                }
            }
            .refreshable { library.refresh() }
            .overlay {
                if library.importing {
                    ProgressView("Importing…")
                        .padding(24)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                }
            }
        }
        .navigationViewStyle(.stack)
        .sheet(isPresented: $pickingGames) {
            DocumentPicker(types: [.item], multiple: true) { library.importFiles($0, asBIOS: false) }
        }
        .sheet(isPresented: $pickingBIOS) {
            DocumentPicker(types: [.item], multiple: false) { library.importFiles($0, asBIOS: true) }
        }
        .fullScreenCover(item: $playing) { game in
            GameView(game: game)
                .environmentObject(library)
        }
        .alert(library.message ?? "", isPresented: Binding(get: { library.message != nil }, set: { if !$0 { library.message = nil } })) {
            Button("OK", role: .cancel) {}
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
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { crashedLog = nil } } }
            }
        }
    }
}

struct CrashReport: Identifiable {
    let url: URL
    var id: URL { url }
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
