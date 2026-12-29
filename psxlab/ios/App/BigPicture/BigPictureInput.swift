import GameController
import SwiftUI

/// Every controller, the Siri Remote and the keyboard, for Big Picture. It looks at the buttons once per screen refresh
/// while Big Picture has the controls, and never installs a handler: those belong to the game (ControllerInput) and the
/// library (LibraryShoulders), and each would otherwise replace the other's.
final class BigPictureInput: ObservableObject {
    enum Button: CaseIterable { case up, down, left, right, a, b, x, y, menu, l1, r1, l2, r2 }

    /// A game controller (not just the Siri Remote) is connected.
    @Published private(set) var padConnected = BigPictureInput.hasPad
    /// What to do with a press. Directions repeat while held; everything else comes once.
    var pressed: ((Button) -> Void)?
    /// In a settings list directions repeat faster, as on Android.
    var inSettings = false

    private var link: CADisplayLink?
    private var before: Set<Button> = []
    private var held: Button?
    private var repeatAt = 0.0
    private var observers: [NSObjectProtocol] = []

    private static var hasPad: Bool { GCController.controllers().contains { $0.extendedGamepad != nil } }

    init() {
        for name in [Notification.Name.GCControllerDidConnect, .GCControllerDidDisconnect] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                self?.padConnected = Self.hasPad
            })
        }
    }

    deinit {
        link?.invalidate()
        observers.forEach(NotificationCenter.default.removeObserver)
    }

    var running: Bool {
        get { link != nil }
        set {
            guard newValue != running else { return }
            link?.invalidate()
            link = nil
            guard newValue else { return }
            before = Self.down()   // a button still held from the game or the library is not a press here
            held = nil
            let link = CADisplayLink(target: Ticker(self), selector: #selector(Ticker.tick))
            link.add(to: .main, forMode: .common)
            self.link = link
        }
    }

    /// The display link keeps its target alive, so it gets a stand-in.
    private final class Ticker: NSObject {
        weak var input: BigPictureInput?
        init(_ input: BigPictureInput) { self.input = input }
        @objc func tick() { input?.poll() }
    }

    private func poll() {
        let now = Self.down()
        let fresh = Button.allCases.filter { now.contains($0) && !before.contains($0) }
        before = now
        let time = CACurrentMediaTime()
        if let held, !now.contains(held) { self.held = nil }
        for button in fresh {
            if [.up, .down, .left, .right].contains(button) {
                held = button
                repeatAt = time + (inSettings ? 0.24 : 0.34)
            }
            pressed?(button)
        }
        if fresh.isEmpty, let held, time >= repeatAt {
            repeatAt = time + (inSettings ? 0.07 : 0.11)
            pressed?(held)
        }
    }

    private static func down() -> Set<Button> {
        var set: Set<Button> = []
        func add(_ button: Button, _ on: Bool) { if on { set.insert(button) } }
        func stick(_ x: Float, _ y: Float) {
            guard max(abs(x), abs(y)) > 0.5 else { return }
            if abs(x) >= abs(y) { set.insert(x > 0 ? .right : .left) } else { set.insert(y > 0 ? .up : .down) }
        }
        for controller in GCController.controllers() {
            if let pad = controller.extendedGamepad {
                add(.up, pad.dpad.up.isPressed); add(.down, pad.dpad.down.isPressed)
                add(.left, pad.dpad.left.isPressed); add(.right, pad.dpad.right.isPressed)
                stick(pad.leftThumbstick.xAxis.value, pad.leftThumbstick.yAxis.value)
                add(.a, pad.buttonA.isPressed); add(.b, pad.buttonB.isPressed)
                add(.x, pad.buttonX.isPressed); add(.y, pad.buttonY.isPressed)
                add(.menu, pad.buttonMenu.isPressed)
                add(.l1, pad.leftShoulder.isPressed); add(.r1, pad.rightShoulder.isPressed)
                add(.l2, pad.leftTrigger.value > 0.5); add(.r2, pad.rightTrigger.value > 0.5)
            } else if let remote = controller.microGamepad {
                // The Siri Remote: swipe or press to move, click to play, Play/Pause for the game's settings, Back for the
                // main settings (and out of them).
                stick(remote.dpad.xAxis.value, remote.dpad.yAxis.value)
                add(.a, remote.buttonA.isPressed)
                add(.y, remote.buttonX.isPressed)
                add(.menu, remote.buttonMenu.isPressed)
            }
        }
        if let keys = GCKeyboard.coalesced?.keyboardInput {
            // The keys that stand for these buttons in a game by default, and the usual menu keys.
            func key(_ button: Button, _ codes: GCKeyCode...) {
                add(button, codes.contains { keys.button(forKeyCode: $0)?.isPressed ?? false })
            }
            key(.up, .upArrow); key(.down, .downArrow); key(.left, .leftArrow); key(.right, .rightArrow)
            key(.a, .returnOrEnter, .spacebar, .keyK)
            key(.b, .keyL, .deleteOrBackspace)
            key(.x, .keyJ)
            key(.y, .keyI)
            key(.menu, .escape)
            key(.l1, .keyQ); key(.r1, .keyE); key(.l2, .one); key(.r2, .three)
        }
        return set
    }
}

#if os(tvOS)
/// While it is on screen and has focus, controllers and the remote talk to the app itself, not to tvOS's focus engine:
/// Back opens Big Picture's settings instead of leaving the app (as ScreenView does for games).
struct RemoteCatcher: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> CatcherController { CatcherController() }
    func updateUIViewController(_ controller: CatcherController, context: Context) {}

    final class CatcherController: GCEventViewController {
        private final class Focus: UIView {
            override var canBecomeFocused: Bool { true }
        }
        override func loadView() { view = Focus() }
        override func viewDidLoad() {
            super.viewDidLoad()
            controllerUserInteractionEnabled = false
        }
        override var preferredFocusEnvironments: [UIFocusEnvironment] { [view] }
        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            setNeedsFocusUpdate()
            updateFocusIfNeeded()
        }
    }
}
#endif
