#if os(iOS)
import GameController
import SwiftUI
import UIKit

/// A mouse or trackpad (Magic Mouse, Magic Trackpad, Bluetooth and USB mice): reports movement and the two buttons.
final class MouseInput {
    /// Right and down are positive, as on the PlayStation Mouse.
    var moved: ((Float, Float) -> Void)?
    var buttons: ((_ left: Bool, _ right: Bool) -> Void)?
    private var observers: [NSObjectProtocol] = []

    init() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .GCMouseDidConnect, object: nil, queue: .main) { [weak self] _ in
            AppLog.write("mouse connected")
            self?.attach()
        })
        observers.append(center.addObserver(forName: .GCMouseDidDisconnect, object: nil, queue: .main) { [weak self] _ in
            AppLog.write("mouse disconnected")
            self?.buttons?(false, false)
        })
        attach()
    }

    deinit { observers.forEach(NotificationCenter.default.removeObserver) }

    private func attach() {
        for mouse in GCMouse.mice() {
            guard let input = mouse.mouseInput else { continue }
            // GameController's Y axis points up.
            input.mouseMovedHandler = { [weak self] _, x, y in self?.moved?(x, -y) }
            let changed: GCControllerButtonValueChangedHandler = { [weak self, weak input] _, _, _ in
                guard let input else { return }
                self?.buttons?(input.leftButton.isPressed, input.rightButton?.isPressed ?? false)
            }
            input.leftButton.pressedChangedHandler = changed
            input.rightButton?.pressedChangedHandler = changed
        }
    }
}

/// Hides the iPad's pointer and keeps it from stopping at the screen's edges while a game uses the mouse.
struct PointerLock: UIViewControllerRepresentable {
    let locked: Bool
    func makeUIViewController(context: Context) -> PointerLockController {
        let controller = PointerLockController()
        controller.locked = locked
        return controller
    }
    func updateUIViewController(_ controller: PointerLockController, context: Context) { controller.locked = locked }
}

final class PointerLockController: UIViewController {
    var locked = false { didSet { if locked != oldValue { setNeedsUpdateOfPrefersPointerLocked() } } }
    override var prefersPointerLocked: Bool { locked }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.isUserInteractionEnabled = false
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // iPadOS asks the topmost controller, and SwiftUI's hosting controllers do not pass the question on.
        var ancestor = parent
        while let controller = ancestor {
            Self.forwardPointerLock(from: controller)
            ancestor = controller.parent
        }
        setNeedsUpdateOfPrefersPointerLocked()
    }

    private static var forwarding: Set<ObjectIdentifier> = []

    private static func forwardPointerLock(from controller: UIViewController) {
        guard let type = object_getClass(controller), forwarding.insert(ObjectIdentifier(type)).inserted else { return }
        let selector = #selector(getter: UIViewController.childViewControllerForPointerLock)
        guard let original = class_getInstanceMethod(UIViewController.self, selector) else { return }
        let child: @convention(block) (UIViewController) -> UIViewController? = { controller in
            controller.children.first { $0.holdsPointerLock }
        }
        // Adds an override to SwiftUI's own class only; false (and no change) if it already has one.
        class_addMethod(type, selector, imp_implementationWithBlock(child), method_getTypeEncoding(original))
    }
}

private extension UIViewController {
    var holdsPointerLock: Bool { self is PointerLockController || children.contains { $0.holdsPointerLock } }
}
#endif
