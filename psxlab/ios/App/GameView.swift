import SwiftUI

/// One running game: the picture, touch controls, game controllers and the pause menu.
struct GameView: View {
    let game: Game
    @EnvironmentObject private var library: GameLibrary
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var session = GameSession()
    @AppStorage("smoothPicture") private var smooth = false
    @AppStorage("showTouchControls") private var showTouch = true
    @AppStorage("analogController") private var analog = false
    @AppStorage("touchStickLayout") private var stickLayout = true

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let host = session.host {
                ScreenView(host: host, smooth: smooth)
                    .aspectRatio(4.0 / 3.0, contentMode: .fit)
                    .ignoresSafeArea()
                if showTouch && !session.controllerConnected {
                    TouchControls(showSticks: analog, stickLayout: $stickLayout,
                                  buttons: { session.touch($0) },
                                  sticks: { session.touchSticks($0, $1) })
                        .ignoresSafeArea()
                }
                VStack {
                    HStack {
                        Spacer()
                        Button { session.pause(true) } label: {
                            Image(systemName: "pause.circle.fill")
                                .font(.system(size: 30))
                                .foregroundColor(.white.opacity(0.6))
                        }
                        .padding(12)
                        Spacer()
                    }
                    Spacer()
                }
                if let failure = session.failure {
                    Text("Emulation stopped: \(failure)")
                        .font(.footnote)
                        .padding(10)
                        .background(.red.opacity(0.85), in: RoundedRectangle(cornerRadius: 8))
                        .padding()
                        .frame(maxHeight: .infinity, alignment: .bottom)
                }
            } else if let error = session.openError {
                VStack(spacing: 16) {
                    Text(error).multilineTextAlignment(.center)
                    Button("Back") { dismiss() }.buttonStyle(.borderedProminent)
                }
                .padding()
            } else {
                ProgressView()
            }
        }
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .onAppear {
            session.open(game: game, library: library, analog: analog)
        }
        .onDisappear { session.close() }
        .onChange(of: scenePhase) { phase in
            AppLog.write("app \(phase == .active ? "active" : phase == .inactive ? "inactive" : "in the background")")
            if phase != .active { session.pause(true) }
        }
        .onChange(of: analog) { session.host?.analogController = $0 }
        .sheet(isPresented: $session.menuShown, onDismiss: { session.pause(false) }) {
            PauseMenu(session: session, smooth: $smooth, showTouch: $showTouch, analog: $analog) {
                session.close()
                dismiss()
            }
        }
    }
}

@MainActor
final class GameSession: ObservableObject {
    @Published private(set) var host: EmulatorHost?
    @Published private(set) var openError: String?
    @Published var menuShown = false
    @Published private(set) var failure: String?
    @Published private(set) var controllerConnected = false
    @Published var notice: String?
    private let controllers = ControllerInput()
    private var touchButtons: PSXButton = []
    private var padButtons: [PSXButton] = [[], []]
    private var poll: Timer?

    func open(game: Game, library: GameLibrary, analog: Bool) {
        guard host == nil else { return }
        do {
            let host = try EmulatorHost(disc: game.url.path, biosDirectory: library.biosFolder.path, saveDirectory: library.savesFolder.path)
            host.analogController = analog
            controllers.changed = { [weak self] port, buttons in self?.controller(port, buttons) }
            controllers.sticks = { [weak host] port, left, right in
                host?.setLeftStickX(left.0, y: left.1, port: port)
                host?.setRightStickX(right.0, y: right.1, port: port)
            }
            host.start()
            self.host = host
            controllerConnected = controllers.connected
            poll = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
                Task { @MainActor in
                    guard let self, let host = self.host else { return }
                    self.failure = host.failure
                    self.controllerConnected = self.controllers.connected
                }
            }
        } catch {
            openError = error.localizedDescription
        }
    }

    func close() {
        poll?.invalidate()
        poll = nil
        host?.stop()
        host = nil
    }

    func pause(_ paused: Bool) {
        host?.isPaused = paused
        if paused { menuShown = true }
    }

    func touch(_ buttons: PSXButton) {
        touchButtons = buttons
        send(port: 0)
    }

    func touchSticks(_ left: CGPoint, _ right: CGPoint) {
        host?.setLeftStickX(Float(left.x), y: Float(left.y), port: 0)
        host?.setRightStickX(Float(right.x), y: Float(right.y), port: 0)
    }

    private func controller(_ port: Int, _ buttons: PSXButton) {
        guard port < 2 else { return }
        padButtons[port] = buttons
        send(port: port)
    }

    private func send(port: Int) {
        let buttons = port == 0 ? padButtons[0].union(touchButtons) : padButtons[port]
        host?.setButtons(buttons.rawValue, port: port)
    }
}

struct PauseMenu: View {
    @ObservedObject var session: GameSession
    @Binding var smooth: Bool
    @Binding var showTouch: Bool
    @Binding var analog: Bool
    let quit: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?

    var body: some View {
        NavigationView {
            List {
                Section {
                    Button("Resume") { dismiss() }
                }
                if let host = session.host, host.discNames.count > 1 {
                    Section(header: Text("Disc"), footer: Text("Change discs when the game asks for the next one.")) {
                        ForEach(Array(host.discNames.enumerated()), id: \.offset) { index, name in
                            Button {
                                do { try host.switch(toDisc: index); dismiss() }
                                catch { message = error.localizedDescription }
                            } label: {
                                HStack {
                                    Text("Disc \(index + 1)")
                                    Text(name).font(.caption).foregroundColor(.secondary).lineLimit(1)
                                    Spacer()
                                    if index == host.currentDisc { Image(systemName: "checkmark") }
                                }
                            }
                        }
                    }
                }
                Section(header: Text("Save states")) {
                    ForEach(1...3, id: \.self) { slot in
                        HStack {
                            Text("Slot \(slot)")
                            Spacer()
                            Button("Save") {
                                do { try session.host?.saveState(toSlot: slot); message = "Saved to slot \(slot)." }
                                catch { message = error.localizedDescription }
                            }
                            .buttonStyle(.bordered)
                            Button("Load") {
                                do { try session.host?.loadState(fromSlot: slot); dismiss() }
                                catch { message = error.localizedDescription }
                            }
                            .buttonStyle(.bordered)
                            .disabled(!(session.host?.hasState(inSlot: slot) ?? false))
                        }
                    }
                }
                Section(header: Text("Settings"), footer: Text("Analog sticks starts the controller in DualShock analog mode and adds a ◎/✚ button above Start that switches the touch controls between the sticks and the D-pad. Games from before the DualShock (Crash Bandicoot, for example) only work with it off, as on a real console.")) {
                    Toggle("Smooth picture", isOn: $smooth)
                    Toggle("Touch controls", isOn: $showTouch)
                    Toggle("Analog sticks", isOn: $analog)
                }
                if let log = AppLog.currentFile {
                    Section(footer: Text("A log of this session (device, game, speed, audio and errors) for bug reports.")) {
                        ShareLink(item: log) { Label("Share Log", systemImage: "doc.text") }
                    }
                }
                Section {
                    Button("Reset Game") { session.host?.reset(); dismiss() }
                    Button("Quit Game", role: .destructive) { dismiss(); quit() }
                }
                if let host = session.host {
                    Section(footer: Text("\(host.gameName) · \(host.serial) · BIOS \(host.biosName)")) {}
                }
            }
            .navigationTitle("Paused")
            .navigationBarTitleDisplayMode(.inline)
            .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK", role: .cancel) {}
            }
        }
    }
}
