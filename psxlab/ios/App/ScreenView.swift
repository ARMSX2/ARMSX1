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
    var lightGun = false

    func makeUIViewController(context: Context) -> ScreenController {
        let controller = ScreenController()
        controller.screen.host = host
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
        controller.screen.highRefresh = highRefresh
        controller.screen.lightGun = lightGun
        return controller
    }
    func updateUIViewController(_ controller: ScreenController, context: Context) {
        controller.screen.smooth = smooth
        controller.screen.integerScaling = integerScaling
        controller.screen.highRefresh = highRefresh
        controller.screen.lightGun = lightGun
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
    var lightGun = false

    func makeUIView(context: Context) -> ScreenLayerView {
        let view = ScreenLayerView()
        view.host = host
        view.smooth = smooth
        view.integerScaling = integerScaling
        view.highRefresh = highRefresh
        view.lightGun = lightGun
        return view
    }
    func updateUIView(_ view: ScreenLayerView, context: Context) {
        view.smooth = smooth; view.integerScaling = integerScaling; view.highRefresh = highRefresh; view.lightGun = lightGun
    }
}
#endif

final class ScreenLayerView: UIView {
    weak var host: EmulatorHost?
    var smooth = false { didSet { picture.magnificationFilter = smooth ? .linear : .nearest } }
    var integerScaling = false { didSet { setNeedsLayout() } }
    /// Frame generation is on: refresh as fast as the screen allows (120 Hz on ProMotion) for its in-between pictures.
    var highRefresh = false { didSet { if highRefresh != oldValue { applyRefreshRate() } } }
    /// A light gun is plugged in: touches on the picture are shots, and a stick or mouse moves a crosshair.
    var lightGun = false { didSet { if lightGun != oldValue { lightGunChanged() } } }
    private var crosshairs: [CAShapeLayer] = []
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

    private func lightGunChanged() {
        #if os(iOS)
        isMultipleTouchEnabled = lightGun
        #endif
        crosshairs.forEach { $0.removeFromSuperlayer() }
        crosshairs = []
        guard lightGun else { return }
        let path = CGMutablePath()
        path.addEllipse(in: CGRect(x: -12, y: -12, width: 24, height: 24))
        for (dx, dy) in [(1.0, 0.0), (-1.0, 0.0), (0.0, 1.0), (0.0, -1.0)] {
            path.move(to: CGPoint(x: dx * 6, y: dy * 6))
            path.addLine(to: CGPoint(x: dx * 18, y: dy * 18))
        }
        for color in [UIColor.systemRed, UIColor.systemBlue] {   // ports 1 and 2
            let shape = CAShapeLayer()
            shape.path = path
            shape.fillColor = nil
            shape.strokeColor = color.cgColor
            shape.lineWidth = 2
            shape.isHidden = true
            layer.addSublayer(shape)
            crosshairs.append(shape)
        }
    }

    private func moveCrosshairs(_ host: EmulatorHost) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, shape) in crosshairs.enumerated() {
            let aim = host.gunCrosshair(forPort: index + 1)
            shape.isHidden = aim.x < 0
            shape.position = CGPoint(x: picture.frame.minX + aim.x * picture.frame.width, y: picture.frame.minY + aim.y * picture.frame.height)
        }
        CATransaction.commit()
    }

    #if os(iOS)
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) { shoot(event) }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) { shoot(event) }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { shoot(event) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { shoot(event) }

    /// One finger fires where it points; a second one reloads (a shot off the screen).
    private func shoot(_ event: UIEvent?) {
        guard lightGun, let host, picture.frame.width > 0, picture.frame.height > 0 else { return }
        let down = (event?.touches(for: self) ?? []).filter { $0.phase != .ended && $0.phase != .cancelled }
        guard down.count == 1, let finger = down.first else { host.aimGunX(0, y: 0, firing: false, reload: down.count > 1); return }
        let point = finger.location(in: self)
        host.aimGunX(Float((point.x - picture.frame.minX) / picture.frame.width), y: Float((point.y - picture.frame.minY) / picture.frame.height),
                     firing: true, reload: false)
    }
    #endif

    @objc private func refresh() {
        // The token also changes between the in-between pictures frame generation makes for one field.
        guard let host else { return }
        if lightGun { moveCrosshairs(host) }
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
