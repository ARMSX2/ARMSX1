// Touch controls exist only on iPhone and iPad; the Apple TV build plays with game controllers.
#if os(iOS)
import SwiftUI
import UIKit

/// On-screen PlayStation controller, drawn and tracked by one UIKit view so every finger is followed
/// independently: a finger on the D-pad or a stick stays with it, other fingers press whatever button
/// they are over (sliding between face buttons works).
struct TouchControls: UIViewRepresentable {
    var showSticks: Bool
    var opacity: Double
    var layoutRevision: Int = 0
    /// With sticks available: true shows the left stick where the D-pad is (and the right stick), false the D-pad.
    @Binding var stickLayout: Bool
    var buttons: (PSXButton) -> Void
    var sticks: (CGPoint, CGPoint) -> Void

    func makeUIView(context: Context) -> TouchPadView {
        let view = TouchPadView()
        configure(view)
        return view
    }
    func updateUIView(_ view: TouchPadView, context: Context) { configure(view) }
    private func configure(_ view: TouchPadView) {
        view.buttonsChanged = buttons
        view.sticksChanged = sticks
        view.layoutToggled = { stickLayout = $0 }
        view.stickLayout = stickLayout
        view.showSticks = showSticks
        view.setControlOpacity(opacity)
        view.setNeedsLayout()
    }
}

final class TouchPadView: UIView {
    var buttonsChanged: ((PSXButton) -> Void)?
    /// Left and right stick, each -1...1 with y pointing down.
    var sticksChanged: ((CGPoint, CGPoint) -> Void)?
    var showSticks = false { didSet { if oldValue != showSticks { refreshLayoutMode() } } }
    var stickLayout = false { didSet { if oldValue != stickLayout { refreshLayoutMode() } } }
    var layoutToggled: ((Bool) -> Void)?
    private var sticksShown: Bool { showSticks && stickLayout }
    private let swap = UILabel()

    /// D-pad or sticks: hide what is not in use and centre the sticks so nothing stays tilted.
    private func refreshLayoutMode() {
        dpad.isHidden = sticksShown
        for stick in sticks { stick.isHidden = !sticksShown }
        swap.isHidden = !showSticks
        swap.text = sticksShown ? "✚" : "◎"
        if !sticksShown && stickValues != [.zero, .zero] { stickValues = [.zero, .zero]; sticksChanged?(.zero, .zero) }
        setNeedsLayout()
    }

    private enum Kind { case button(PSXButton), dpad, stick(Int) }
    private struct Control { let kind: Kind; let view: UIView }
    private var controls: [Control] = []
    private var sticks: [UIView] = []
    private var knobs: [UIView] = []
    private var arrows: [UIView] = []
    private var dpad = UIView()
    private var bound: [ObjectIdentifier: Int] = [:]   // touch -> control it started on (d-pad and sticks)
    private var pressed: PSXButton = []
    private var stickValues: [CGPoint] = [.zero, .zero]
    private var stickOrigins: [CGPoint] = [.zero, .zero]

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .clear
        func add(_ label: String, _ button: PSXButton, round: Bool, small: Bool = false) {
            let view = UILabel()
            view.text = label
            view.textAlignment = .center
            view.textColor = .white
            view.font = .systemFont(ofSize: small ? 11 : 20, weight: .bold)
            view.backgroundColor = UIColor.white.withAlphaComponent(0.22)
            view.layer.masksToBounds = true
            view.tag = round ? 1 : 0
            addSubview(view)
            controls.append(Control(kind: .button(button), view: view))
        }
        add("L2", .l2, round: false); add("L1", .l1, round: false)
        add("R2", .r2, round: false); add("R1", .r1, round: false)
        add("SELECT", .select, round: false, small: true); add("START", .start, round: false, small: true)
        add("△", .triangle, round: true); add("□", .square, round: true)
        add("○", .circle, round: true); add("✕", .cross, round: true)

        dpad.backgroundColor = UIColor.white.withAlphaComponent(0.12)
        dpad.layer.masksToBounds = true
        for index in 0..<4 {
            let arrow = UIImageView(image: UIImage(systemName: "arrowtriangle.up.fill"))
            arrow.tintColor = UIColor.white.withAlphaComponent(0.5)
            arrow.contentMode = .scaleAspectFit
            arrow.transform = CGAffineTransform(rotationAngle: CGFloat(index) * .pi / 2)
            dpad.addSubview(arrow)
            arrows.append(arrow)
        }
        addSubview(dpad)
        controls.append(Control(kind: .dpad, view: dpad))

        for index in 0..<2 {
            let base = UIView()
            base.backgroundColor = UIColor.white.withAlphaComponent(0.12)
            base.layer.borderColor = UIColor.white.withAlphaComponent(0.3).cgColor
            base.layer.borderWidth = 1.5
            base.isHidden = true
            let knob = UIView()
            knob.backgroundColor = UIColor.white.withAlphaComponent(0.4)
            knob.isUserInteractionEnabled = false
            base.addSubview(knob)
            addSubview(base)
            sticks.append(base)
            knobs.append(knob)
            controls.append(Control(kind: .stick(index), view: base))
        }
        swap.textAlignment = .center
        swap.textColor = .white
        swap.font = .systemFont(ofSize: 18, weight: .bold)
        swap.backgroundColor = UIColor.white.withAlphaComponent(0.22)
        swap.layer.masksToBounds = true
        swap.isHidden = true
        swap.text = "◎"
        addSubview(swap)
        setControlOpacity(0.75)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    // Keep the touch-receiving root fully opaque so even invisible controls receive input.
    func setControlOpacity(_ opacity: Double) {
        let value = CGFloat(min(1, max(0, opacity)))
        for control in controls { control.view.alpha = value }
        swap.alpha = value
    }

    // MARK: layout

    override func layoutSubviews() {
        super.layoutSubviews()
        for control in controls { control.view.transform = .identity }
        let b = bounds, inset = safeAreaInsets
        let portrait = b.height > b.width
        let unit = max(44, min(b.width, b.height) * (portrait ? 0.12 : 0.11))
        let left = inset.left + unit * 0.4, right = b.width - inset.right - unit * 0.4
        let bottom = b.height - max(inset.bottom, unit * 0.25)
        let top = portrait ? b.height * 0.5 : max(inset.top, unit * 0.4)

        func place(_ button: PSXButton, _ rect: CGRect) {
            for control in controls {
                if case .button(let kind) = control.kind, kind == button {
                    control.view.frame = rect
                    control.view.layer.cornerRadius = control.view.tag == 1 ? rect.width / 2 : rect.height / 2
                }
            }
        }
        let shoulder = CGSize(width: unit * 1.6, height: unit * 0.7)
        place(.l2, CGRect(origin: CGPoint(x: left, y: top), size: shoulder))
        place(.l1, CGRect(origin: CGPoint(x: left, y: top + unit * 0.85), size: shoulder))
        place(.r2, CGRect(origin: CGPoint(x: right - shoulder.width, y: top), size: shoulder))
        place(.r1, CGRect(origin: CGPoint(x: right - shoulder.width, y: top + unit * 0.85), size: shoulder))

        // D-pad and face buttons: low on the screen, or in the middle when the sticks take the bottom.
        let padSize = unit * 3
        let clusterY: CGFloat
        if portrait { clusterY = sticksShown ? b.height * 0.66 : bottom - unit * 2.2 }
        else { clusterY = sticksShown ? b.height * 0.5 : bottom - padSize / 2 }
        dpad.frame = CGRect(x: left, y: clusterY - padSize / 2, width: padSize, height: padSize)
        dpad.layer.cornerRadius = padSize / 2
        let arrowSize = unit * 0.55
        for (index, arrow) in arrows.enumerated() {
            let angle = CGFloat(index) * .pi / 2
            let center = CGPoint(x: padSize / 2 + sin(angle) * padSize * 0.32, y: padSize / 2 - cos(angle) * padSize * 0.32)
            arrow.bounds = CGRect(x: 0, y: 0, width: arrowSize, height: arrowSize)
            arrow.center = center
        }
        let d = unit * 1.05, faceCenter = CGPoint(x: right - d * 1.5, y: clusterY)
        place(.triangle, CGRect(x: faceCenter.x - d / 2, y: faceCenter.y - d * 1.5, width: d, height: d))
        place(.cross, CGRect(x: faceCenter.x - d / 2, y: faceCenter.y + d * 0.5, width: d, height: d))
        place(.square, CGRect(x: faceCenter.x - d * 1.5, y: faceCenter.y - d / 2, width: d, height: d))
        place(.circle, CGRect(x: faceCenter.x + d * 0.5, y: faceCenter.y - d / 2, width: d, height: d))

        let small = CGSize(width: unit * 1.25, height: unit * 0.5)
        let middleY = portrait ? bottom - unit * 0.4 : bottom - small.height
        place(.select, CGRect(x: b.midX - small.width - unit * 0.2, y: middleY - small.height / 2, width: small.width, height: small.height))
        place(.start, CGRect(x: b.midX + unit * 0.2, y: middleY - small.height / 2, width: small.width, height: small.height))

        // Swap button above Select/Start.
        let swapSize = unit * 0.75
        swap.frame = CGRect(x: b.midX - swapSize / 2, y: middleY - small.height / 2 - swapSize - unit * 0.25, width: swapSize, height: swapSize)
        swap.layer.cornerRadius = swapSize / 2

        // Sticks: the left one takes the D-pad's place, the right one sits inside the face buttons.
        let stickSize = unit * 2.5
        let rightY = portrait ? bottom - unit * 0.9 - stickSize / 2 : bottom - stickSize / 2
        let rightX = portrait ? right - stickSize / 2 : faceCenter.x - d * 1.5 - unit * 0.4 - stickSize / 2
        for (index, base) in sticks.enumerated() {
            let size = index == 0 ? padSize : stickSize
            base.bounds = CGRect(x: 0, y: 0, width: size, height: size)
            base.center = index == 0 ? CGPoint(x: dpad.frame.midX, y: dpad.frame.midY) : CGPoint(x: rightX, y: rightY)
            base.layer.cornerRadius = size / 2
            let knob = knobs[index]
            knob.bounds = CGRect(x: 0, y: 0, width: size * 0.45, height: size * 0.45)
            knob.layer.cornerRadius = size * 0.225
            knob.center = CGPoint(x: size / 2 + stickValues[index].x * size * 0.3, y: size / 2 + stickValues[index].y * size * 0.3)
        }
        let orientation = portrait ? "portrait" : "landscape"
        for (index, control) in controls.enumerated() {
            let adjustment = TouchLayoutStore.read(orientation, index)
            let old = control.view.frame
            let width = min(b.width, old.width * adjustment.scale)
            let height = min(b.height, old.height * adjustment.scale)
            let x = min(max(width / 2, old.midX + adjustment.x * b.width), b.width - width / 2)
            let y = min(max(height / 2, old.midY + adjustment.y * b.height), b.height - height / 2)
            control.view.bounds.size = old.size
            control.view.center = CGPoint(x: x, y: y)
            control.view.transform = CGAffineTransform(scaleX: width / max(1, old.width), y: height / max(1, old.height))
        }
    }

    // MARK: touches

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            let point = touch.location(in: self)
            if !swap.isHidden && swap.frame.insetBy(dx: -8, dy: -8).contains(point) {
                stickLayout.toggle()
                layoutToggled?(stickLayout)
                AppLog.write("touch controls: \(stickLayout ? "sticks" : "D-pad")")
                bound[ObjectIdentifier(touch)] = -1   // the swap button presses nothing else
                continue
            }
            for (index, control) in controls.enumerated() where !control.view.isHidden {
                switch control.kind {
                case .dpad where control.view.frame.insetBy(dx: -12, dy: -12).contains(point):
                    bound[ObjectIdentifier(touch)] = index
                case .stick(let stick) where control.view.frame.insetBy(dx: -16, dy: -16).contains(point):
                    bound[ObjectIdentifier(touch)] = index
                    stickOrigins[stick] = CGPoint(x: control.view.frame.midX, y: control.view.frame.midY)
                default: break
                }
            }
        }
        update(event)
    }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) { update(event) }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, event) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, event) }

    private func finish(_ touches: Set<UITouch>, _ event: UIEvent?) {
        update(event, ending: touches)
        for touch in touches { bound[ObjectIdentifier(touch)] = nil }
    }

    private func update(_ event: UIEvent?, ending: Set<UITouch> = []) {
        var buttons: PSXButton = []
        var values: [CGPoint] = [.zero, .zero]
        let active = (event?.allTouches ?? []).filter { !ending.contains($0) && $0.phase != .ended && $0.phase != .cancelled }
        for touch in active {
            let point = touch.location(in: self)
            if let index = bound[ObjectIdentifier(touch)] {
                guard index >= 0 else { continue }
                switch controls[index].kind {
                case .dpad: buttons.formUnion(direction(point, in: controls[index].view.frame))
                case .stick(let stick):
                    let radius = controls[index].view.frame.width * 0.4
                    var v = CGPoint(x: (point.x - stickOrigins[stick].x) / radius, y: (point.y - stickOrigins[stick].y) / radius)
                    let length = hypot(v.x, v.y)
                    if length > 1 { v = CGPoint(x: v.x / length, y: v.y / length) }
                    values[stick] = v
                case .button: break
                }
                continue
            }
            for control in controls {
                if case .button(let button) = control.kind, control.view.frame.insetBy(dx: -6, dy: -6).contains(point) {
                    buttons.insert(button)
                }
            }
        }
        // Highlight what is held.
        for control in controls {
            switch control.kind {
            case .button(let button): control.view.backgroundColor = UIColor.white.withAlphaComponent(buttons.contains(button) ? 0.6 : 0.22)
            case .dpad:
                for (index, arrow) in arrows.enumerated() {
                    let held = [PSXButton.up, .right, .down, .left][index]
                    arrow.tintColor = UIColor.white.withAlphaComponent(buttons.contains(held) ? 1 : 0.5)
                }
            case .stick: break
            }
        }
        if buttons != pressed { pressed = buttons; buttonsChanged?(buttons) }
        if sticksShown && values != stickValues {
            stickValues = values
            sticksChanged?(values[0], values[1])
            setNeedsLayout()
        }
    }

    /// Eight-way: the finger's angle from the pad's centre picks one or two arrows.
    private func direction(_ point: CGPoint, in frame: CGRect) -> PSXButton {
        let dx = point.x - frame.midX, dy = point.y - frame.midY
        guard hypot(dx, dy) > frame.width * 0.1 else { return [] }
        let angle = atan2(-dy, dx) * 180 / .pi   // 0 right, 90 up
        var result: PSXButton = []
        if angle > 22.5 && angle < 157.5 { result.insert(.up) }
        if angle < -22.5 && angle > -157.5 { result.insert(.down) }
        if abs(angle) < 67.5 { result.insert(.right) }
        if abs(angle) > 112.5 { result.insert(.left) }
        return result
    }
}

struct TouchAdjustment: Codable {
    var x: CGFloat = 0
    var y: CGFloat = 0
    var scale: CGFloat = 1
}
enum TouchLayoutStore {
    static let names = ["L2", "L1", "R2", "R1", "Select", "Start", "Triangle", "Square", "Circle", "Cross", "D-pad", "Left stick", "Right stick"]
    static func key(_ orientation: String, _ index: Int) -> String { "touchLayout.\(orientation).\(index)" }
    static func read(_ orientation: String, _ index: Int) -> TouchAdjustment {
        guard let data = UserDefaults.standard.data(forKey: key(orientation, index)), let value = try? JSONDecoder().decode(TouchAdjustment.self, from: data) else { return TouchAdjustment() }
        return value
    }
    static func write(_ value: TouchAdjustment, _ orientation: String, _ index: Int) {
        if let data = try? JSONEncoder().encode(value) { UserDefaults.standard.set(data, forKey: key(orientation, index)) }
    }
}
struct TouchLayoutEditor: View {
    @State private var orientation = "portrait"
    @State private var selected = 0
    @State private var adjustment = TouchAdjustment()
    @State private var revision = 0
    @State private var sticks = false
    var body: some View {
        List {
            Section {
                Picker("Orientation", selection: $orientation) { Text("Portrait").tag("portrait"); Text("Landscape").tag("landscape") }
                Picker("Control", selection: $selected) {
                    ForEach(TouchLayoutStore.names.indices, id: \.self) { Text(TouchLayoutStore.names[$0]).tag($0) }
                }
                Toggle("Preview analog sticks", isOn: $sticks)
                TouchControls(showSticks: true, opacity: 1, layoutRevision: revision, stickLayout: $sticks, buttons: { _ in }, sticks: { _, _ in })
                    .aspectRatio(orientation == "portrait" ? 0.55 : 1.8, contentMode: .fit)
                    .background(Color.black).allowsHitTesting(false)
            }
            Section("Position and size") {
                Text("Horizontal offset: \(Int(adjustment.x * 100))%")
                Slider(value: $adjustment.x, in: -0.5...0.5, step: 0.01)
                Text("Vertical offset: \(Int(adjustment.y * 100))%")
                Slider(value: $adjustment.y, in: -0.5...0.5, step: 0.01)
                Text("Size: \(Int(adjustment.scale * 100))%")
                Slider(value: $adjustment.scale, in: 0.5...1.5, step: 0.05)
                Button("Reset this control") { adjustment = TouchAdjustment(); save() }
                Button("Reset this orientation", role: .destructive) {
                    for index in TouchLayoutStore.names.indices { UserDefaults.standard.removeObject(forKey: TouchLayoutStore.key(orientation, index)) }
                    load(); revision += 1
                }
            }
        }
        .navigationTitle("Touch layout")
        .onAppear { load() }
        .onChange(of: orientation) { _ in load() }
        .onChange(of: selected) { _ in load() }
        .onChange(of: adjustment.x) { _ in save() }
        .onChange(of: adjustment.y) { _ in save() }
        .onChange(of: adjustment.scale) { _ in save() }
    }
    private func load() { adjustment = TouchLayoutStore.read(orientation, selected) }
    private func save() { TouchLayoutStore.write(adjustment, orientation, selected); revision += 1 }
}
#endif
