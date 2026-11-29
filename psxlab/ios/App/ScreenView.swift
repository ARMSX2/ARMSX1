import SwiftUI
import UIKit

/// Shows the engine's newest picture, stretched to the 4:3 area SwiftUI gives it.
struct ScreenView: UIViewRepresentable {
    let host: EmulatorHost
    var smooth: Bool

    func makeUIView(context: Context) -> ScreenLayerView {
        let view = ScreenLayerView()
        view.host = host
        view.smooth = smooth
        return view
    }
    func updateUIView(_ view: ScreenLayerView, context: Context) { view.smooth = smooth }
}

final class ScreenLayerView: UIView {
    weak var host: EmulatorHost?
    var smooth = false { didSet { layer.magnificationFilter = smooth ? .linear : .nearest } }
    private var link: CADisplayLink?
    private var shown: UInt64 = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        layer.contentsGravity = .resize
        layer.magnificationFilter = .nearest
        layer.minificationFilter = .linear
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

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
            layer.contents = image
            CATransaction.commit()
        }
    }
}
