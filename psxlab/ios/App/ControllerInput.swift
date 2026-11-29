import GameController

/// MFi, Xbox, PlayStation and Switch controllers through the GameController framework: the first two drive ports 1 and 2.
final class ControllerInput {
    var changed: ((Int, PSXButton) -> Void)?
    var sticks: ((Int, (Float, Float), (Float, Float)) -> Void)?
    private var observers: [NSObjectProtocol] = []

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

    var connected: Bool { !GCController.controllers().isEmpty }

    private func attach() {
        for (port, controller) in GCController.controllers().prefix(2).enumerated() {
            guard let pad = controller.extendedGamepad else { continue }
            controller.playerIndex = GCControllerPlayerIndex(rawValue: port) ?? .indexUnset
            pad.valueChangedHandler = { [weak self] pad, _ in self?.read(pad, port: port) }
            read(pad, port: port)
        }
    }

    private func read(_ pad: GCExtendedGamepad, port: Int) {
        var buttons: PSXButton = []
        func map(_ input: GCControllerButtonInput?, _ button: PSXButton) { if input?.isPressed == true { buttons.insert(button) } }
        map(pad.dpad.up, .up); map(pad.dpad.down, .down); map(pad.dpad.left, .left); map(pad.dpad.right, .right)
        map(pad.buttonA, .cross); map(pad.buttonB, .circle); map(pad.buttonX, .square); map(pad.buttonY, .triangle)
        map(pad.leftShoulder, .l1); map(pad.rightShoulder, .r1); map(pad.leftTrigger, .l2); map(pad.rightTrigger, .r2)
        map(pad.leftThumbstickButton, .l3); map(pad.rightThumbstickButton, .r3)
        map(pad.buttonMenu, .start); map(pad.buttonOptions, .select)
        changed?(port, buttons)
        // GameController's Y axis points up; the PlayStation's points down.
        sticks?(port, (pad.leftThumbstick.xAxis.value, -pad.leftThumbstick.yAxis.value),
                (pad.rightThumbstick.xAxis.value, -pad.rightThumbstick.yAxis.value))
    }
}
