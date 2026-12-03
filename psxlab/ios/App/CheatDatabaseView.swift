import SwiftUI

private struct CheatCatalogue: Identifiable {
    let id: String
    let title: String
}
private struct CheatEntry: Identifiable {
    let id: Int
    var name: String
    var words: [UInt32] = []
    var supported = true
}
struct CheatDatabaseView: View {
    let host: EmulatorHost
    @State private var catalogues: [CheatCatalogue] = []
    @State private var selected = ""
    @State private var entries: [CheatEntry] = []
    @State private var enabled: Set<Int> = []
    @State private var master = false
    @State private var message = ""
    private var folder: URL? { Bundle.main.resourceURL?.appendingPathComponent("cheat-catalogue") }
    private var key: String { "cheats." + host.serial + "." + selected }
    private func normalized(_ value: String) -> String {
        value.uppercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }
    var body: some View {
        List {
            Section("Game: " + host.serial) {
                if catalogues.isEmpty { Text(message.isEmpty ? "No verified catalogue for this game." : message) }
                else {
                    Picker("Catalogue", selection: $selected) {
                        ForEach(catalogues) { Text($0.title).tag($0.id) }
                    }
                    Toggle("Enable cheats", isOn: $master)
                }
            }
            Section("Cheats") {
                ForEach(entries) { entry in
                    Toggle(entry.name, isOn: Binding(get: { enabled.contains(entry.id) }, set: { on in
                        if on { enabled.insert(entry.id) } else { enabled.remove(entry.id) }
                        apply()
                    })).disabled(!entry.supported || entry.words.isEmpty)
                    if !entry.supported { Text("Unsupported code type").font(.caption).foregroundColor(.secondary) }
                }
            }
            Section { Text("Cheats modify game memory. Back up saves before using them. Turning cheats off does not undo memory already changed.").font(.footnote) }
        }
        .navigationTitle("Cheat database")
        .onAppear { loadIndex() }
        .onChange(of: selected) { _ in loadCatalogue() }
        .onChange(of: master) { _ in apply() }
    }
    private func loadIndex() {
        guard let folder, let raw = try? String(contentsOf: folder.appendingPathComponent("ps1-cheats-index.tsv"), encoding: .utf8) else { message = "Bundled database unavailable."; return }
        let serial = normalized(host.serial)
        catalogues = raw.components(separatedBy: .newlines).compactMap { line in
            let f = line.components(separatedBy: "\t")
            guard f.count == 6, f[0].count == 20, f[0].allSatisfy({ $0.isHexDigit }), !serial.isEmpty,
                  f[2].components(separatedBy: ",").contains(where: { normalized($0) == serial }) else { return nil }
            return CheatCatalogue(id: f[0], title: f[1])
        }
        let previous = UserDefaults.standard.string(forKey: "cheatCatalogue." + host.serial)
        selected = catalogues.first(where: { $0.id == previous })?.id ?? catalogues.first?.id ?? ""
        loadCatalogue()
    }
    private func loadCatalogue() {
        entries = []; enabled = []; master = false
        guard let folder, catalogues.contains(where: { $0.id == selected }),
              let raw = try? String(contentsOf: folder.appendingPathComponent(selected + ".cht"), encoding: .utf8) else { host.setCheatGroups([]); return }
        var current: CheatEntry?
        for rawLine in raw.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("[") {
                if let current { entries.append(current) }
                current = CheatEntry(id: entries.count, name: String(line.dropFirst().prefix(while: { $0 != "]" })))
            } else if !line.isEmpty && !line.hasPrefix("#") && !line.hasPrefix(";") && !line.hasPrefix("//") && !line.hasPrefix("@") {
                let fields = line.split(whereSeparator: { $0.isWhitespace || $0 == ":" || $0 == "," })
                if fields.count >= 2, fields[0].count == 8, let code = UInt32(fields[0], radix: 16), let value = UInt32(fields[1], radix: 16) {
                    if current == nil { current = CheatEntry(id: entries.count, name: "Unnamed codes") }
                    let type = code >> 24
                    if !([0x30,0x80,0x50].contains(type) || (0xd0...0xd3).contains(type) || (0xe0...0xe3).contains(type)) { current?.supported = false }
                    current?.words.append(contentsOf: [code,value])
                } else { current?.supported = false }
            }
        }
        if let current { entries.append(current) }
        enabled = Set(UserDefaults.standard.array(forKey: key) as? [Int] ?? [])
        master = UserDefaults.standard.bool(forKey: key + ".master")
        UserDefaults.standard.set(selected, forKey: "cheatCatalogue." + host.serial)
        apply()
    }
    private func apply() {
        UserDefaults.standard.set(Array(enabled), forKey: key)
        UserDefaults.standard.set(master, forKey: key + ".master")
        let groups: [[NSNumber]] = master ? entries.filter { enabled.contains($0.id) && $0.supported }.map { $0.words.map { NSNumber(value: $0) } } : []
        host.setCheatGroups(groups)
    }
}
