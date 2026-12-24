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
    var highRefresh = false

    func makeUIViewController(context: Context) -> ScreenController {
        let controller = ScreenController()
        controller.screen.host = host
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
        controller.screen.highRefresh = highRefresh
        return controller
    }
    func updateUIViewController(_ controller: ScreenController, context: Context) {
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
        controller.screen.highRefresh = highRefresh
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
    var highRefresh = false

    func makeUIView(context: Context) -> ScreenLayerView {
        let view = ScreenLayerView()
        view.host = host
        view.smooth = smooth
        view.integerScaling = integerScaling
        view.highRefresh = highRefresh
        return view
    }
    func updateUIView(_ view: ScreenLayerView, context: Context) {
        view.smooth = smooth; view.integerScaling = integerScaling; view.highRefresh = highRefresh
    }
}
#endif

final class ScreenLayerView: UIView {
    weak var host: EmulatorHost?
    var smooth = false { didSet { picture.magnificationFilter = smooth ? .linear : .nearest } }
    var integerScaling = false { didSet { setNeedsLayout() } }
    /// Frame generation is on: refresh as fast as the screen allows (120 Hz on ProMotion) for its in-between pictures.
    var highRefresh = false { didSet { if highRefresh != oldValue { applyRefreshRate() } } }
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
        applyRefreshRate()
    }

    private func applyRefreshRate() {
        let fastest = Float(window?.screen.maximumFramesPerSecond ?? 60)
        host?.displayRefreshRate = Double(fastest)
        guard let link else { return }
        link.preferredFrameRateRange = highRefresh && fastest > 60
            ? CAFrameRateRange(minimum: 60, maximum: fastest, preferred: fastest) : .default
    }

    @objc private func refresh() {
        // The token also changes between the in-between pictures frame generation makes for one field.
        guard let host else { return }
        let token = host.displayToken
        guard token != shown else { return }
        shown = token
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
