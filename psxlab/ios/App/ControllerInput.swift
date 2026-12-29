import GameController

/// MFi, Xbox, PlayStation and Switch controllers through the GameController framework: the first two drive
/// ports 1 and 2. Reports the physical buttons held; InputSettings decides what they mean.
final class ControllerInput {
    var changed: ((Int, Set<PadButton>) -> Void)?
    var sticks: ((Int, (Float, Float), (Float, Float)) -> Void)?
    /// How far the left and right triggers are pulled, 0 to 1.
    var triggers: ((Int, Float, Float) -> Void)?
    /// The Siri Remote's Back (Menu) or Play/Pause button was pressed (Apple TV): the game opens its pause menu.
    var remoteMenu: (() -> Void)?
    private var observers: [NSObjectProtocol] = []
    var limit = 2
    /// The controllers in play, in port order.
    private var ports: [GCController] = []
    private let rumble = ControllerRumble()
    func refresh() { attach() }

    init() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { [weak self] note in
            AppLog.write("controller connected: \((note.object as? GCController)?.vendorName ?? "unknown")")
            self?.attach()
        })
        observers.append(center.addObserver(forName: .GCControllerDidDisconnect, object: nil, queue: .main) { [weak self] note in
            AppLog.write("controller disconnected: \((note.object as? GCController)?.vendorName ?? "unknown")")
            self?.attach()
        })
        GCController.startWirelessControllerDiscovery {}
        attach()
    }

    deinit {
        observers.forEach(NotificationCenter.default.removeObserver)
        GCController.stopWirelessControllerDiscovery()
    }

    var connected: Bool { GCController.controllers().contains(where: Self.playable) }

    /// Vibrate each port's controller at the level the game asks for (0 to 1).
    func vibrate(_ level: (Int) -> Float) {
        for (port, controller) in ports.enumerated() { rumble.set(controller, level(port)) }
    }
    /// Vibrate the iPhone itself, for the touch controls.
    func vibratePhone(_ level: Float) { rumble.setPhone(level) }
    func stopVibration() { rumble.stopAll() }

    private func attach() {
        let active = GCController.controllers().filter(Self.playable)
        for controller in active {
            controller.extendedGamepad?.valueChangedHandler = nil
            controller.physicalInputProfile.valueDidChangeHandler = nil
        }
        for port in 0..<8 { changed?(port, []); sticks?(port, (0, 0), (0, 0)); triggers?(port, 0, 0) }
        rumble.forget()
        ports = Array(active.prefix(limit))
        for (port, controller) in active.prefix(limit).enumerated() {
            controller.playerIndex = GCControllerPlayerIndex(rawValue: port) ?? .indexUnset
            guard let pad = controller.extendedGamepad else {
                let profile = controller.physicalInputProfile
                profile.valueDidChangeHandler = { [weak self] profile, _ in self?.read(simple: profile, port: port) }
                read(simple: profile, port: port)
                continue
            }
            // The Home button is ours (pause menu), not the system's game overlay.
            pad.buttonHome?.preferredSystemGestureState = .disabled
            pad.valueChangedHandler = { [weak self] pad, _ in self?.read(pad, port: port) }
            read(pad, port: port)
        }
        #if os(tvOS)
        // The Siri Remote has only the micro gamepad profile. While the game screen has focus its buttons reach
        // only GameController, so Back opens the pause menu instead of leaving the game.
        for remote in GCController.controllers() where remote.extendedGamepad == nil {
            guard let micro = remote.microGamepad else { continue }
            let pressed: GCControllerButtonValueChangedHandler = { [weak self] _, _, down in if down { self?.remoteMenu?() } }
            micro.buttonMenu.pressedChangedHandler = pressed
            micro.buttonX.pressedChangedHandler = pressed
        }
        #endif
    }

    /// Full gamepads, and simpler controllers with at least an A button and a D-pad or stick (a single Joy-Con, an
    /// arcade stick, a one-handed pad), but not the Siri Remote.
    private static func playable(_ controller: GCController) -> Bool {
        if controller.extendedGamepad != nil { return true }
        let profile = controller.physicalInputProfile
        return !controller.productCategory.contains("Remote") && profile.buttons["Button A"] != nil
            && (profile.dpads["Direction Pad"] ?? profile.dpads["Left Thumbstick"]) != nil
    }

    /// A controller without the extended profile, by GameController's element names (GCInputNames.h). Its only stick
    /// also works as the D-pad, which every game understands.
    private func read(simple profile: GCPhysicalInputProfile, port: Int) {
        var held: Set<PadButton> = []
        let names: [(String, PadButton)] = [
            ("Button A", .a), ("Button B", .b), ("Button X", .x), ("Button Y", .y),
            ("Left Shoulder", .leftShoulder), ("Right Shoulder", .rightShoulder),
            ("Left Trigger", .leftTrigger), ("Right Trigger", .rightTrigger),
            ("Left Thumbstick Button", .leftStick), ("Right Thumbstick Button", .rightStick),
            ("Button Menu", .menu), ("Button Options", .options), ("Button Home", .home)]
        for (name, button) in names where profile.buttons[name]?.isPressed == true { held.insert(button) }
        for name in ["Direction Pad", "Left Thumbstick"] {
            guard let pad = profile.dpads[name] else { continue }
            if pad.yAxis.value > 0.5 { held.insert(.dpadUp) }
            if pad.yAxis.value < -0.5 { held.insert(.dpadDown) }
            if pad.xAxis.value < -0.5 { held.insert(.dpadLeft) }
            if pad.xAxis.value > 0.5 { held.insert(.dpadRight) }
        }
        changed?(port, held)
    }

    private func read(_ pad: GCExtendedGamepad, port: Int) {
        var held: Set<PadButton> = []
        func map(_ input: GCControllerButtonInput?, _ button: PadButton) { if input?.isPressed == true { held.insert(button) } }
        map(pad.dpad.up, .dpadUp); map(pad.dpad.down, .dpadDown); map(pad.dpad.left, .dpadLeft); map(pad.dpad.right, .dpadRight)
        map(pad.buttonA, .a); map(pad.buttonB, .b); map(pad.buttonX, .x); map(pad.buttonY, .y)
        map(pad.leftShoulder, .leftShoulder); map(pad.rightShoulder, .rightShoulder)
        map(pad.leftTrigger, .leftTrigger); map(pad.rightTrigger, .rightTrigger)
        map(pad.leftThumbstickButton, .leftStick); map(pad.rightThumbstickButton, .rightStick)
        map(pad.buttonMenu, .menu); map(pad.buttonOptions, .options); map(pad.buttonHome, .home)
        changed?(port, held)
        triggers?(port, pad.leftTrigger.value, pad.rightTrigger.value)
        // GameController's Y axis points up; the PlayStation's points down.
        sticks?(port, (pad.leftThumbstick.xAxis.value, -pad.leftThumbstick.yAxis.value),
                (pad.rightThumbstick.xAxis.value, -pad.rightThumbstick.yAxis.value))
    }
}

/// A hardware keyboard (iPad keyboards, Bluetooth keyboards): reports each key's HID usage code as it goes down or up.
final class KeyboardInput {
    /// One handler per keyboard is allowed, so the game and the settings share this instance.
    static let shared = KeyboardInput()
    var keyChanged: ((Int, Bool) -> Void)?
    /// While set, the next key pressed goes here (assigning a key in the settings) instead of to the game.
    var capture: ((Int) -> Void)?
    private var observers: [NSObjectProtocol] = []

    private init() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .GCKeyboardDidConnect, object: nil, queue: .main) { [weak self] _ in
            AppLog.write("keyboard connected")
            self?.attach()
        })
        observers.append(center.addObserver(forName: .GCKeyboardDidDisconnect, object: nil, queue: .main) { _ in
            AppLog.write("keyboard disconnected")
        })
        attach()
    }

    deinit { observers.forEach(NotificationCenter.default.removeObserver) }

    var connected: Bool { GCKeyboard.coalesced != nil }

    private func attach() {
        GCKeyboard.coalesced?.keyboardInput?.keyChangedHandler = { [weak self] _, _, code, pressed in
            let usage = code.rawValue
            DispatchQueue.main.async {
                guard let self else { return }
                if let capture = self.capture {
                    if pressed { self.capture = nil; capture(usage) }
                    return
                }
                self.keyChanged?(usage, pressed)
            }
        }
    }
}
