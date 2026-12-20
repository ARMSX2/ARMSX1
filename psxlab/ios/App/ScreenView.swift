import SwiftUI
import UIKit

#if os(tvOS)
import GameController

/// Shows the engine's newest picture, stretched to the 4:3 area SwiftUI gives it.
/// On the Apple TV the picture sits in a GCEventViewController: while it has focus, controller buttons go only to
/// the game (GameController), so ○ (B) and the remote's Back button neither close the game nor move focus.
struct ScreenView: UIViewControllerRepresentable {
    let host: EmulatorHost
    var smooth: Bool
    var integerScaling: Bool

    func makeUIViewController(context: Context) -> ScreenController {
        let controller = ScreenController()
        controller.screen.host = host
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
        return controller
    }
    func updateUIViewController(_ controller: ScreenController, context: Context) {
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
    }
}

final class ScreenController: GCEventViewController {
    let screen = ScreenLayerView()
    override func loadView() { view = screen }
    override func viewDidLoad() {
        super.viewDidLoad()
        controllerUserInteractionEnabled = false
    }
    override var preferredFocusEnvironments: [UIFocusEnvironment] { [screen] }
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        setNeedsFocusUpdate()
        updateFocusIfNeeded()
    }
}
#else
/// Shows the engine's newest picture, stretched to the 4:3 area SwiftUI gives it.
struct ScreenView: UIViewRepresentable {
    let host: EmulatorHost
    var smooth: Bool
    var integerScaling: Bool

    func makeUIView(context: Context) -> ScreenLayerView {
        let view = ScreenLayerView()
        view.host = host
        view.smooth = smooth
        view.integerScaling = integerScaling
        return view
    }
    func updateUIView(_ view: ScreenLayerView, context: Context) { view.smooth = smooth; view.integerScaling = integerScaling }
}
#endif

final class ScreenLayerView: UIView {
    weak var host: EmulatorHost?
    var smooth = false { didSet { picture.magnificationFilter = smooth ? .linear : .nearest } }
    var integerScaling = false { didSet { setNeedsLayout() } }
    private let picture = CALayer()
    private var sourceSize = CGSize.zero
    private var link: CADisplayLink?
    private var shown: UInt64 = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        layer.addSublayer(picture)
        picture.contentsGravity = .resize
        picture.magnificationFilter = .nearest
        picture.minificationFilter = .linear
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    #if os(tvOS)
    /// Focusable, so the Apple TV's focus rests on the game screen (and its GCEventViewController) during play.
    override var canBecomeFocused: Bool { true }
    #endif

    override func layoutSubviews() {
        super.layoutSubviews()
        var size = bounds.size
        if integerScaling && sourceSize.width > 0 && sourceSize.height > 0 {
            let scale = window?.screen.scale ?? contentScaleFactor
            let factor = floor(min(size.width * scale / sourceSize.width, size.height * scale / sourceSize.height))
            if factor >= 1 { size = CGSize(width: sourceSize.width * factor / scale, height: sourceSize.height * factor / scale) }
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        picture.frame = CGRect(x: bounds.midX - size.width / 2, y: bounds.midY - size.height / 2, width: size.width, height: size.height)
        CATransaction.commit()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        link?.invalidate()
        link = nil
        guard window != nil else { return }
        let link = CADisplayLink(target: self, selector: #selector(refresh))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    @objc private func refresh() {
        guard let host, host.frameCounter != shown else { return }
        shown = host.frameCounter
        if let image = host.copyFrameImage() {
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            picture.contents = image
            let size = CGSize(width: CGFloat(image.width), height: CGFloat(image.height))
            if size != sourceSize { sourceSize = size; setNeedsLayout() }
            CATransaction.commit()
        }
    }
}
