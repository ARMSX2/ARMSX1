import SwiftUI

/// One running game: the picture, touch controls, game controllers, keyboard, hotkeys and the pause menu.
struct GameView: View {
    let game: Game
    @EnvironmentObject private var library: GameLibrary
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var session = GameSession()
    @ObservedObject private var input = InputSettings.shared
    @AppStorage("integerScaling") private var integerScaling = false
    @AppStorage("pictureAspect") private var pictureAspect = "4:3"
    @AppStorage("multitapMask") private var multitapMask = 0
    @AppStorage("port1Device") private var port1Device = 0
    @AppStorage("port2Device") private var port2Device = 0
    @AppStorage("smoothPicture") private var smooth = false
    @AppStorage("frameGeneration") private var frameGeneration = false
    @AppStorage("frameGenerationMultiplier") private var frameGenerationMultiplier = 0
    @AppStorage("cpuOverclock") private var cpuOverclock = 100
    @AppStorage("showTouchControls") private var showTouch = true
    @AppStorage("touchControlOpacity") private var touchOpacity = 0.75
    @AppStorage("analogController") private var analog = false
    @AppStorage("touchStickLayout") private var stickLayout = true

    @State private var overrides: GameOverrides?
    private var profileKey: String { "gameSettings." + game.url.lastPathComponent.lowercased() }
    private var effective: GameOverrides {
        overrides ?? GameOverrides(smooth: smooth, integerScaling: integerScaling, aspect: pictureAspect, touch: showTouch, opacity: touchOpacity, analog: analog, multitap: multitapMask, frameGeneration: frameGeneration, frameGenerationMultiplier: frameGenerationMultiplier, cpuOverclock: cpuOverclock, port1Device: port1Device, port2Device: port2Device)
    }
    /// Profiles saved before frame generation existed have no value for it: they follow the global setting.
    private var effectiveFrameGeneration: Bool { overrides?.frameGeneration ?? frameGeneration }
    private var effectiveMultiplier: Int { overrides?.frameGenerationMultiplier ?? frameGenerationMultiplier }
    private var effectiveOverclock: Int { overrides?.cpuOverclock ?? cpuOverclock }
    private var devices: [Int] { [overrides?.port1Device ?? port1Device, overrides?.port2Device ?? port2Device] }
    private var lightGun: Bool { devices.contains(PortDevice.lightGun.rawValue) }
    private var usesPointer: Bool { lightGun || devices.contains(PortDevice.mouse.rawValue) }
    private func plugIn() { for (index, device) in devices.enumerated() { session.host?.setDevice(device, port: index + 1) } }
    private func persistProfile() {
        if let overrides, let data = try? JSONEncoder().encode(overrides) { UserDefaults.standard.set(data, forKey: profileKey) }
        else { UserDefaults.standard.removeObject(forKey: profileKey) }
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let host = session.host {
                ScreenView(host: host, smooth: effective.smooth, integerScaling: effective.integerScaling, highRefresh: effectiveFrameGeneration, lightGun: lightGun)
                    .aspectRatio(effective.aspect == "Stretch" ? nil : effective.aspect == "16:9" ? 16.0 / 9.0 : 4.0 / 3.0, contentMode: .fit)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .ignoresSafeArea()
                #if os(iOS)
                PointerLock(locked: usesPointer && !session.menuShown).allowsHitTesting(false)
                if lightGun {
                    if effective.touch && !session.controllerConnected {
                        GunControls(opacity: effective.opacity) { session.host?.setGunA($0, b: $1, reload: $2) }
                    }
                } else if effective.touch && !session.controllerConnected {
                    TouchControls(showSticks: effective.analog, opacity: effective.opacity, stickLayout: $stickLayout,
                                  buttons: { session.touch($0) },
                                  sticks: { session.touchSticks($0, $1) })
                        .ignoresSafeArea()
                }
                topButtons
                #else
                if !session.controllerConnected {
                    Text("Connect a game controller to play. Back on the remote opens the pause menu.")
                        .font(.system(size: 26, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 30).padding(.vertical, 16)
                        .background(Capsule().fill(Color.black.opacity(0.7)))
                        .frame(maxHeight: .infinity, alignment: .bottom)
                        .padding(.bottom, 60)
                        .allowsHitTesting(false)
                }
                #endif
                if let notice = session.notice {
                    Text(notice)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16).padding(.vertical, 9)
                        .background(Capsule().fill(Color.black.opacity(0.7)))
                        .frame(maxHeight: .infinity, alignment: .top)
                        .padding(.top, 58)
                        .transition(.opacity)
                        .allowsHitTesting(false)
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
        .animation(.easeInOut(duration: 0.2), value: session.notice)
        .hidesSystemOverlays()
        #if os(tvOS)
        // If Back reaches tvOS after all (the game screen lost focus), it pauses rather than closing the game.
        .onExitCommand { session.remoteMenu() }
        #endif
        .onAppear {
            if let data = UserDefaults.standard.data(forKey: profileKey) { overrides = try? JSONDecoder().decode(GameOverrides.self, from: data) }
            session.open(game: game, library: library, analog: effective.analog, multitap: effective.multitap)
            plugIn()
            session.host?.cpuOverclock = effectiveOverclock
            session.host?.frameGenerationMultiplier = effectiveMultiplier
            session.host?.frameGeneration = effectiveFrameGeneration
            session.host?.smoothPicture = effective.smooth
        }
        .onDisappear { session.close() }
        .onChange(of: scenePhase) { phase in
            AppLog.write("app \(phase == .active ? "active" : phase == .inactive ? "inactive" : "in the background")")
            if phase != .active { session.pause(true) }
        }
        .onChange(of: effective.analog) { session.host?.analogController = $0 }
        .onChange(of: effectiveFrameGeneration) { session.host?.frameGeneration = $0 }
        .onChange(of: effectiveMultiplier) { session.host?.frameGenerationMultiplier = $0 }
        .onChange(of: effectiveOverclock) { session.host?.cpuOverclock = $0 }
        .onChange(of: devices) { _ in plugIn() }
        .onChange(of: effective.smooth) { session.host?.smoothPicture = $0 }
        .onChange(of: overrides) { _ in persistProfile() }
        .sheet(isPresented: $session.menuShown, onDismiss: { session.resume() }) {
            PauseMenu(session: session, smooth: $smooth, showTouch: $showTouch, analog: $analog, profile: $overrides, defaults: GameOverrides(smooth: smooth, integerScaling: integerScaling, aspect: pictureAspect, touch: showTouch, opacity: touchOpacity, analog: analog, multitap: multitapMask, frameGeneration: frameGeneration, frameGenerationMultiplier: frameGenerationMultiplier, cpuOverclock: cpuOverclock, port1Device: port1Device, port2Device: port2Device)) {
                session.close()
                dismiss()
            }
        }
    }

    /// Pause (or, hidden, an invisible spot that still pauses), and with quick buttons on: save, slot, load and fast-forward.
    private var topButtons: some View {
        VStack {
            HStack(spacing: 10) {
                Spacer()
                if input.config.quickButtons {
                    QuickButton(symbol: "square.and.arrow.down", label: "Save") { session.quickSave() }
                    Button { session.changeSlot(1) } label: {
                        Text("Slot \(session.slot)").font(.system(size: 13, weight: .bold)).foregroundColor(.white.opacity(0.75))
                            .padding(.horizontal, 10).frame(height: 34)
                            .background(Capsule().fill(Color.white.opacity(0.14)))
                    }
                    QuickButton(symbol: "arrow.counterclockwise", label: "Load") { session.quickLoad() }
                }
                // Hidden, the spot stays tappable so touch-only players can still pause.
                Button { session.pause(true) } label: {
                    if input.config.showPauseButton {
                        Image(systemName: "pause.circle.fill").font(.system(size: 30)).foregroundColor(.white.opacity(0.6))
                    } else {
                        Color.clear.frame(width: 34, height: 34).contentShape(Rectangle())
                    }
                }
                .accessibilityLabel("Pause")
                if input.config.quickButtons {
                    QuickButton(symbol: session.fastForward ? "forward.fill" : "forward", label: "Fast-forward", highlighted: session.fastForward) {
                        session.toggleFastForward()
                    }
                }
                Spacer()
            }
            .padding(12)
            Spacer()
        }
    }
}

struct QuickButton: View {
    let symbol: String
    let label: String
    var highlighted = false
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(.white.opacity(highlighted ? 1 : 0.7))
                .frame(width: 34, height: 34)
                .background(Circle().fill(Color.white.opacity(highlighted ? 0.35 : 0.14)))
        }
        .accessibilityLabel(label)
    }
}

@MainActor
final class GameSession: ObservableObject {
    static let slots = 5
    @Published private(set) var host: EmulatorHost?
    @Published private(set) var openError: String?
    @Published var menuShown = false
    @Published private(set) var failure: String?
    @Published private(set) var controllerConnected = false
    @Published private(set) var notice: String?
    @Published private(set) var slot = max(1, min(GameSession.slots, UserDefaults.standard.integer(forKey: "stateSlot")))
    @Published private(set) var fastForward = false
    private let controllers = ControllerInput()
    private let keyboard = KeyboardInput.shared
    private let settings = InputSettings.shared
    #if os(iOS)
    private let mouse = MouseInput()
    #endif
    private var touchButtons: PSXButton = []
    private var padHeld = Array(repeating: Set<PadButton>(), count: 8)
    private var keysHeld: Set<Int> = []
    private var poll: Timer?
    private var rumbleTimer: Timer?
    private var noticeTimer: Timer?
    // Hotkey modifier handling: the modifier reaches the game only as a tap or a hold that used no hotkey.
    private var modifierDown: Date?
    private var modifierUsed = false
    private var modifierPassThrough = false
    private var modifierTap: Date?
    private var holdFastForward = false   // from a "hold" hotkey; a toggle sets fastForward directly

    func open(game: Game, library: GameLibrary, analog: Bool, multitap: Int) {
        guard host == nil else { return }
        do {
            let host = try EmulatorHost(disc: game.url.path, biosDirectory: library.biosFolder.path, saveDirectory: library.savesFolder.path)
            host.analogController = analog
            host.multitapMask = multitap
            controllers.limit = 2 + (multitap & 1 != 0 ? 3 : 0) + (multitap & 2 != 0 ? 3 : 0)
            controllers.changed = { [weak self] port, held in self?.controller(port, held) }
            controllers.remoteMenu = { [weak self] in self?.remoteMenu() }
            controllers.sticks = { [weak host] port, left, right in
                host?.setLeftStickX(left.0, y: left.1, port: port)
                host?.setRightStickX(right.0, y: right.1, port: port)
            }
            controllers.triggers = { [weak host] port, left, right in host?.setLeftTrigger(left, right: right, port: port) }
            keyboard.keyChanged = { [weak self] code, pressed in self?.key(code, pressed) }
            #if os(iOS)
            mouse.moved = { [weak host] x, y in
                let speed = Float(UserDefaults.standard.object(forKey: "mouseSpeed") as? Double ?? 1)
                host?.moveMouseX(x * speed, y: y * speed)
            }
            mouse.buttons = { [weak host] left, right in host?.setMouseLeft(left, right: right) }
            #endif
            self.host = host
            controllers.refresh()
            host.start()
            controllerConnected = controllers.connected || keyboard.connected
            poll = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.tick() }
            }
            rumbleTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / 30, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.vibrate() }
            }
        } catch {
            openError = error.localizedDescription
        }
    }

    func close() {
        poll?.invalidate()
        poll = nil
        rumbleTimer?.invalidate()
        rumbleTimer = nil
        controllers.stopVibration()
        host?.stop()
        host = nil
    }

    private func vibrate() {
        guard let host else { return }
        let on = settings.config.vibration
        controllers.vibrate { on ? host.rumble(forPort: $0) : 0 }
        #if os(iOS)
        controllers.vibratePhone(settings.config.phoneVibration && !controllerConnected ? host.rumble(forPort: 0) : 0)
        #endif
    }

    func pause(_ paused: Bool) {
        host?.isPaused = paused
        if paused { menuShown = true }
    }

    /// The pause menu closed.
    func resume() {
        menuClosedAt = Date()
        pause(false)
    }

    /// The Siri Remote's Back or Play/Pause. The press that closes the pause menu also reaches GameController,
    /// so a press right after the menu closed must not open it again.
    func remoteMenu() {
        guard host != nil, !menuShown, Date().timeIntervalSince(menuClosedAt) > 0.6 else { return }
        pause(true)
    }
    private var menuClosedAt = Date.distantPast

    private var pollCount = 0
    private func tick() {
        guard let host else { return }
        pollCount += 1
        if pollCount % 5 == 0 {
            failure = host.failure
            controllerConnected = controllers.connected || keyboard.connected
        }
        // A held modifier that used no hotkey becomes the game button it is mapped to.
        if let down = modifierDown, !modifierUsed, !modifierPassThrough, Date().timeIntervalSince(down) > 0.35 {
            modifierPassThrough = true
            send(port: 0)
        }
        if let tap = modifierTap, Date().timeIntervalSince(tap) > 0.12 { modifierTap = nil; send(port: 0) }
    }

    // MARK: actions

    func show(_ text: String) {
        notice = text
        noticeTimer?.invalidate()
        noticeTimer = Timer.scheduledTimer(withTimeInterval: 1.6, repeats: false) { [weak self] _ in
            Task { @MainActor in self?.notice = nil }
        }
    }

    func quickSave() {
        guard let host else { return }
        do { try host.saveState(toSlot: slot); show("Saved to slot \(slot)") }
        catch { show("Save failed: \(error.localizedDescription)") }
    }

    func quickLoad() {
        guard let host else { return }
        guard host.hasState(inSlot: slot) else { show("Slot \(slot) is empty"); return }
        do { try host.loadState(fromSlot: slot); show("Loaded slot \(slot)") }
        catch { show("Load failed: \(error.localizedDescription)") }
    }

    func changeSlot(_ step: Int) {
        slot = (slot - 1 + step + Self.slots) % Self.slots + 1
        UserDefaults.standard.set(slot, forKey: "stateSlot")
        let filled = host?.hasState(inSlot: slot) ?? false
        show("Slot \(slot)\(filled ? "" : " (empty)")")
        AppLog.write("state slot \(slot)")
    }

    func setSlot(_ value: Int) {
        slot = max(1, min(Self.slots, value))
        UserDefaults.standard.set(slot, forKey: "stateSlot")
    }

    func toggleFastForward() {
        fastForward.toggle()
        applySpeed()
        show(fastForward ? speedText : "Normal speed")
    }

    private var speedText: String { settings.config.fastForwardSpeed == 0 ? "Fast-forward ▸▸ max" : "Fast-forward ▸▸ \(settings.config.fastForwardSpeed)×" }

    private func applySpeed() {
        let fast = fastForward || holdFastForward
        host?.speed = fast ? Double(settings.config.fastForwardSpeed) : 1
    }

    private func perform(_ action: HotkeyAction, pressed: Bool) {
        switch action {
        case .fastForwardHold:
            if holdFastForward != pressed { holdFastForward = pressed; applySpeed(); if pressed { show(speedText) } }
        case _ where !pressed: break
        case .saveState: quickSave()
        case .loadState: quickLoad()
        case .nextSlot: changeSlot(1)
        case .previousSlot: changeSlot(-1)
        case .fastForwardToggle: toggleFastForward()
        case .pauseMenu: pause(true)
        }
    }

    // MARK: input

    func touch(_ buttons: PSXButton) {
        touchButtons = buttons
        send(port: 0)
    }

    func touchSticks(_ left: CGPoint, _ right: CGPoint) {
        host?.setLeftStickX(Float(left.x), y: Float(left.y), port: 0)
        host?.setRightStickX(Float(right.x), y: Float(right.y), port: 0)
    }

    private func controller(_ port: Int, _ held: Set<PadButton>) {
        guard port >= 0 && port < padHeld.count else { return }
        let before = padHeld[port]
        padHeld[port] = held
        if port == 0 { hotkeys(before: before, now: held) }
        send(port: port)
    }

    /// Hotkeys on the first controller: the modifier plus a button, Home, or both stick clicks.
    private func hotkeys(before: Set<PadButton>, now: Set<PadButton>) {
        let config = settings.config
        let modifier = config.hotkeyModifier
        if now.contains(modifier) && !before.contains(modifier) {
            modifierDown = Date(); modifierUsed = false; modifierPassThrough = false
        }
        if !now.contains(modifier) && before.contains(modifier) {
            if !modifierUsed && !modifierPassThrough { modifierTap = Date() }   // a quick press is still the game's button
            modifierDown = nil
            if holdFastForward { perform(.fastForwardHold, pressed: false) }
        }
        let pressed = now.subtracting(before), released = before.subtracting(now)
        if now.contains(modifier) {
            for (action, button) in config.padHotkeys where button != modifier {
                if pressed.contains(button) { modifierUsed = true; perform(action, pressed: true) }
                if released.contains(button) && action == .fastForwardHold { perform(action, pressed: false) }
            }
        }
        if config.pauseOnHome && pressed.contains(.home) { perform(.pauseMenu, pressed: true) }
        if config.pauseOnStickClicks && now.isSuperset(of: [.leftStick, .rightStick]) && !before.isSuperset(of: [.leftStick, .rightStick]) {
            perform(.pauseMenu, pressed: true)
        }
    }

    private func key(_ code: Int, _ pressed: Bool) {
        if pressed { keysHeld.insert(code) } else { keysHeld.remove(code) }
        if !controllerConnected && pressed { controllerConnected = true }   // the keyboard is being used: hide the touch controls
        for (action, key) in settings.config.keyHotkeys where key == code {
            perform(action, pressed: pressed)
        }
        send(port: 0)
    }

    private func gameButtons(port: Int) -> PSXButton {
        let config = settings.config
        var held = padHeld[port]
        var hotkeyButtons: Set<PadButton> = []
        if port == 0 {
            let modifier = config.hotkeyModifier
            if held.contains(modifier) {
                // While the modifier is held, the buttons that have hotkeys are hotkeys, not game buttons.
                hotkeyButtons = Set(config.padHotkeys.values)
                if !modifierPassThrough { held.remove(modifier) }
            }
            if modifierTap != nil { held.insert(modifier) }
            if config.pauseOnHome { held.remove(.home) }
        }
        var buttons: PSXButton = []
        for (control, button) in config.pad where held.contains(button) && !hotkeyButtons.contains(button) {
            buttons.insert(control.button)
        }
        if port == 0 {
            let hotkeyKeys = Set(config.keyHotkeys.values)
            for (control, key) in config.keys where keysHeld.contains(key) && !hotkeyKeys.contains(key) {
                buttons.insert(control.button)
            }
            buttons.formUnion(touchButtons)
        }
        return buttons
    }

    private func send(port: Int) {
        host?.setButtons(gameButtons(port: port).rawValue, port: port)
    }
}

struct PauseMenu: View {
    @ObservedObject var session: GameSession
    @Binding var smooth: Bool
    @Binding var showTouch: Bool
    @Binding var analog: Bool
    @Binding var profile: GameOverrides?
    let defaults: GameOverrides
    let quit: () -> Void
    @ObservedObject private var input = InputSettings.shared
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?

    var body: some View {
        NavigationView {
            List {
                Section {
                    Button("Resume") { dismiss() }
                    Button(session.fastForward ? "Normal Speed" : "Fast-Forward") { session.toggleFastForward(); dismiss() }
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
                Section(header: Text("Save states"), footer: Text("The marked slot is the one quick save, quick load and the hotkeys use.")) {
                    ForEach(1...GameSession.slots, id: \.self) { slot in
                        HStack {
                            Button { session.setSlot(slot) } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: slot == session.slot ? "largecircle.fill.circle" : "circle")
                                    Text("Slot \(slot)").foregroundColor(.primary)
                                }
                            }
                            .buttonStyle(.plain)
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
                if let host = session.host { Section("Cheats") { NavigationLink("Cheat database") { CheatDatabaseView(host: host) } } }
                Section(header: Text("Per-game settings"), footer: Text("Overrides apply only to this game. Multitap changes require reopening the game.")) {
                    Toggle("Use custom settings", isOn: Binding(get: { profile != nil }, set: { profile = $0 ? defaults : nil }))
                    if profile != nil {
                        GameOverrideRows(profile: Binding(get: { profile ?? defaults }, set: { profile = $0 }))
                    }
                }
                Section(header: Text("Settings"), footer: Text(Platform.isTV
                    ? "Analog sticks starts the controller in DualShock analog mode. Games from before the DualShock (Crash Bandicoot, for example) only work with it off, as on a real console."
                    : "Analog sticks starts the controller in DualShock analog mode and adds a ◎/✚ button above Start that switches the touch controls between the sticks and the D-pad. Games from before the DualShock (Crash Bandicoot, for example) only work with it off, as on a real console. With the pause button hidden, tapping the top middle of the screen still pauses.")) {
                    NavigationLink { InputSettingsView() } label: { Label("Controls & Hotkeys", systemImage: "gamecontroller") }
                    DisplayOptionsRow()
                    OverclockRow()
                    Toggle("Smooth picture", isOn: $smooth)
                    #if os(iOS)
                    Toggle("Touch controls", isOn: $showTouch)
                    TouchControlOpacityRow()
                    Toggle("Pause button", isOn: $input.config.showPauseButton)
                    #endif
                    Toggle("Analog sticks", isOn: $analog)
                }
                if let host = session.host, host.frameGeneration {
                    Section(footer: Text(host.frameGenerationStatus)) {}
                }
                if let log = AppLog.currentFile {
                    #if os(iOS)
                    Section(footer: Text("A log of this session (device, game, speed, audio and errors) for bug reports.")) {
                        ShareLink(item: log) { Label("Share Log", systemImage: "doc.text") }
                    }
                    #else
                    Section(footer: Text("To report a bug, download this log from Add Files from a Computer in the library menu.")) {
                        Label(log.lastPathComponent, systemImage: "doc.text")
                    }
                    #endif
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
            .inlineNavigationTitle()
            .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK", role: .cancel) {}
            }
        }
    }
}

struct GameOverrides: Codable, Equatable {
    var smooth: Bool
    var integerScaling: Bool
    var aspect: String
    var touch: Bool
    var opacity: Double
    var analog: Bool
    var multitap: Int
    /// Optional: profiles saved before frame generation existed still decode (nil follows the global setting).
    var frameGeneration: Bool?
    var frameGenerationMultiplier: Int?
    var cpuOverclock: Int?
    /// Nil follows the global setting, as above.
    var port1Device: Int?
    var port2Device: Int?
}
struct GameOverrideRows: View {
    @Binding var profile: GameOverrides
    @AppStorage("cpuOverclock") private var globalOverclock = 100   // what a profile without its own value runs at
    var body: some View {
        Toggle("Smooth picture", isOn: $profile.smooth)
        Toggle("Frame generation", isOn: Binding(get: { profile.frameGeneration ?? false }, set: { profile.frameGeneration = $0 }))
        if profile.frameGeneration ?? false {
            FrameGenerationMultiplierPicker(multiplier: Binding(get: { profile.frameGenerationMultiplier ?? 0 }, set: { profile.frameGenerationMultiplier = $0 }))
        }
        OverclockPicker(percent: Binding(get: { profile.cpuOverclock ?? globalOverclock }, set: { profile.cpuOverclock = $0 }))
        Toggle("Integer scaling", isOn: $profile.integerScaling)
        Picker("Aspect ratio", selection: $profile.aspect) {
            Text("Original 4:3").tag("4:3")
            Text("16:9").tag("16:9")
            Text("Stretch").tag("Stretch")
        }
        #if os(iOS)
        Toggle("Touch controls", isOn: $profile.touch)
        Slider(value: $profile.opacity, in: 0...1, step: 0.05) { Text("Touch opacity") }
        #endif
        Toggle("Analog sticks", isOn: $profile.analog)
        Picker("Multitap", selection: $profile.multitap) {
            Text("Disabled").tag(0); Text("Port 1").tag(1); Text("Port 2").tag(2); Text("Both").tag(3)
        }
        PortDevicePicker(title: "Port 1", device: Binding(get: { profile.port1Device ?? 0 }, set: { profile.port1Device = $0 }))
        PortDevicePicker(title: "Port 2", device: Binding(get: { profile.port2Device ?? 0 }, set: { profile.port2Device = $0 }))
    }
}
