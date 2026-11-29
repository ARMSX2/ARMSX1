import SwiftUI

/// On-screen PlayStation controller. Each control reports through `set`, so several can be held at once.
struct TouchControls: View {
    let set: (PSXButton, Bool) -> Void
    var opacity: Double = 0.45

    var body: some View {
        GeometryReader { geometry in
            let size = min(geometry.size.width, geometry.size.height)
            let unit = max(44, size * 0.11)
            ZStack {
                // Shoulders
                VStack {
                    HStack {
                        VStack(spacing: 8) {
                            HoldButton(label: "L2", button: .l2, width: unit * 1.6, height: unit * 0.7, set: set)
                            HoldButton(label: "L1", button: .l1, width: unit * 1.6, height: unit * 0.7, set: set)
                        }
                        Spacer()
                        VStack(spacing: 8) {
                            HoldButton(label: "R2", button: .r2, width: unit * 1.6, height: unit * 0.7, set: set)
                            HoldButton(label: "R1", button: .r1, width: unit * 1.6, height: unit * 0.7, set: set)
                        }
                    }
                    Spacer()
                }
                .padding(.top, unit * 0.9)
                // D-pad and face buttons
                VStack {
                    Spacer()
                    HStack(alignment: .bottom) {
                        DirectionPad(size: unit * 3, set: set)
                        Spacer()
                        VStack(spacing: 10) {
                            HStack(spacing: 18) {
                                HoldButton(label: "SELECT", button: .select, width: unit * 1.2, height: unit * 0.5, set: set)
                                HoldButton(label: "START", button: .start, width: unit * 1.2, height: unit * 0.5, set: set)
                            }
                        }
                        Spacer()
                        FaceButtons(unit: unit, set: set)
                    }
                }
                .padding(.bottom, unit * 0.5)
            }
            .padding(.horizontal, unit * 0.5)
            .opacity(opacity)
        }
    }
}

/// A button that is pressed while a finger is on it.
struct HoldButton: View {
    let label: String
    let button: PSXButton
    let width: CGFloat
    let height: CGFloat
    let set: (PSXButton, Bool) -> Void
    var circle = false
    @State private var down = false

    var body: some View {
        Text(label)
            .font(.system(size: min(height, width) * (circle ? 0.42 : 0.36), weight: .bold, design: .rounded))
            .foregroundColor(.white)
            .frame(width: width, height: height)
            .background(Group {
                if circle { Circle().fill(Color.white.opacity(down ? 0.55 : 0.22)) }
                else { RoundedRectangle(cornerRadius: height / 2).fill(Color.white.opacity(down ? 0.55 : 0.22)) }
            })
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { _ in if !down { down = true; set(button, true) } }
                .onEnded { _ in down = false; set(button, false) })
    }
}

struct FaceButtons: View {
    let unit: CGFloat
    let set: (PSXButton, Bool) -> Void
    var body: some View {
        let d = unit * 1.05
        VStack(spacing: 0) {
            HoldButton(label: "△", button: .triangle, width: d, height: d, set: set, circle: true)
            HStack(spacing: d * 0.9) {
                HoldButton(label: "□", button: .square, width: d, height: d, set: set, circle: true)
                HoldButton(label: "○", button: .circle, width: d, height: d, set: set, circle: true)
            }
            HoldButton(label: "✕", button: .cross, width: d, height: d, set: set, circle: true)
        }
    }
}

/// Eight-way pad: the finger's direction from the centre picks one or two arrows.
struct DirectionPad: View {
    let size: CGFloat
    let set: (PSXButton, Bool) -> Void
    @State private var held: PSXButton = []

    var body: some View {
        ZStack {
            Circle().fill(Color.white.opacity(0.12))
            ForEach(0..<4) { index in
                Image(systemName: "arrowtriangle.up.fill")
                    .font(.system(size: size * 0.16))
                    .foregroundColor(.white.opacity(highlighted(index) ? 0.95 : 0.5))
                    .offset(y: -size * 0.32)
                    .rotationEffect(.degrees(Double(index) * 90))
            }
        }
        .frame(width: size, height: size)
        .contentShape(Circle())
        .gesture(DragGesture(minimumDistance: 0)
            .onChanged { value in update(direction(value.location)) }
            .onEnded { _ in update([]) })
    }

    private func highlighted(_ index: Int) -> Bool {
        [PSXButton.up, .right, .down, .left][index].isSubset(of: held)
    }

    private func direction(_ point: CGPoint) -> PSXButton {
        let dx = point.x - size / 2, dy = point.y - size / 2
        guard dx * dx + dy * dy > (size * 0.1) * (size * 0.1) else { return [] }
        let angle = atan2(-dy, dx) * 180 / .pi   // 0 = right, 90 = up
        var result: PSXButton = []
        if angle > 22.5 && angle < 157.5 { result.insert(.up) }
        if angle < -22.5 && angle > -157.5 { result.insert(.down) }
        if abs(angle) < 67.5 { result.insert(.right) }
        if abs(angle) > 112.5 { result.insert(.left) }
        return result
    }

    private func update(_ next: PSXButton) {
        for button in [PSXButton.up, .down, .left, .right] {
            let was = held.contains(button), now = next.contains(button)
            if was != now { set(button, now) }
        }
        held = next
    }
}
