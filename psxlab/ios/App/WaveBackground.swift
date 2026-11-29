import SwiftUI

/// The library's animated backdrop: soft flowing waves and drifting PlayStation symbols over a
/// vertical gradient, ported from android/.../ui/home/LibraryWaveBackground.kt.
struct WaveBackground: View {
    var base: Color = Arms.wave

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0)) { timeline in
            Canvas { context, size in
                let t = timeline.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 100_000)
                Self.draw(context: &context, size: size, t: CGFloat(t), base: UIColor(base))
            }
        }
    }

    private static let glyphs: [(x: CGFloat, y: CGFloat, kind: Int, scale: CGFloat)] = [
        (0.10, 0.05, 0, 1.1), (0.24, 0.55, 1, 0.8), (0.38, 0.30, 2, 1.0), (0.52, 0.80, 3, 0.9), (0.63, 0.15, 1, 1.2),
        (0.71, 0.62, 0, 0.75), (0.82, 0.40, 3, 1.05), (0.90, 0.90, 2, 0.85), (0.46, 0.05, 0, 0.7), (0.16, 0.72, 3, 0.95),
    ]

    private static func draw(context: inout GraphicsContext, size: CGSize, t: CGFloat, base: UIColor) {
        let w = size.width, h = size.height
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        base.getRed(&r, green: &g, blue: &b, alpha: &a)
        func scaled(_ v: CGFloat, _ alpha: CGFloat = 1) -> Color { Color(.sRGB, red: min(1, r * v), green: min(1, g * v), blue: min(1, b * v), opacity: alpha) }
        func lighter(_ amount: CGFloat, _ alpha: CGFloat) -> Color {
            Color(.sRGB, red: r + (1 - r) * amount, green: g + (1 - g) * amount, blue: b + (1 - b) * amount, opacity: alpha)
        }
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
            Gradient(stops: [.init(color: scaled(0.10), location: 0), .init(color: scaled(0.35), location: 0.55), .init(color: scaled(0.85), location: 1)]),
            startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))

        let samples = 64, step = w / CGFloat(samples), twoPi = CGFloat.pi * 2
        for layer in 0..<4 {
            let f = CGFloat(layer) / 3
            let baseY = h * (0.40 + 0.16 * f), amp = h * (0.05 + 0.028 * (1 - f))
            let length = 1.05 + 0.5 * f, speed = 0.26 + 0.14 * f
            let phase = t * speed + CGFloat(layer) * 2.2
            func waveY(_ nx: CGFloat) -> CGFloat {
                baseY + amp * sin(nx * length * twoPi + phase) + amp * 0.34 * sin(nx * length * 2.1 * twoPi - phase * 1.35 + CGFloat(layer))
            }
            var body = Path(), crest = Path()
            body.move(to: CGPoint(x: 0, y: h + 2))
            for i in 0...samples {
                let point = CGPoint(x: CGFloat(i) * step, y: waveY(CGFloat(i) / CGFloat(samples)))
                body.addLine(to: point)
                if i == 0 { crest.move(to: point) } else { crest.addLine(to: point) }
            }
            body.addLine(to: CGPoint(x: w, y: h + 2))
            body.closeSubpath()
            let tint = 0.30 + 0.22 * f
            context.fill(body, with: .linearGradient(Gradient(stops: [
                .init(color: lighter(tint, 0), location: 0),
                .init(color: lighter(tint, 0.10 + 0.05 * f), location: 0.05),
                .init(color: scaled(1.06, 0.04 + 0.03 * f), location: 0.55),
                .init(color: scaled(0.75, 0), location: 1),
            ]), startPoint: CGPoint(x: 0, y: baseY - amp * 1.6), endPoint: CGPoint(x: 0, y: h)))
            context.stroke(crest, with: .color(lighter(0.62, 0.07 + 0.07 * f)),
                           style: StrokeStyle(lineWidth: min(w, h) * (0.008 + 0.004 * f), lineCap: .round))
        }

        let glyphColor = lighter(0.6, 0.06)
        for (i, spot) in glyphs.enumerated() {
            let drift = t * (0.012 + 0.006 * CGFloat(i % 3)) + spot.y
            let y = h * (1.1 - drift.truncatingRemainder(dividingBy: 1.2))
            let x = w * (spot.x + 0.02 * sin(t * 0.2 + CGFloat(i))).truncatingRemainder(dividingBy: 1)
            let radius = min(w, h) * 0.04 * spot.scale
            let style = StrokeStyle(lineWidth: radius * 0.14, lineCap: .round)
            var path = Path()
            switch spot.kind {
            case 1: path.addEllipse(in: CGRect(x: x - radius * 0.82, y: y - radius * 0.82, width: radius * 1.64, height: radius * 1.64))
            case 3:
                let side = radius * 1.35
                path.addRect(CGRect(x: -side / 2, y: -side / 2, width: side, height: side))
                path = path.applying(CGAffineTransform(rotationAngle: (t + CGFloat(i)) * 6 * .pi / 180)).applying(CGAffineTransform(translationX: x, y: y))
            case 2:
                let s = radius * 0.7
                path.move(to: CGPoint(x: x - s, y: y - s)); path.addLine(to: CGPoint(x: x + s, y: y + s))
                path.move(to: CGPoint(x: x - s, y: y + s)); path.addLine(to: CGPoint(x: x + s, y: y - s))
            default:
                path.move(to: CGPoint(x: x, y: y - radius))
                path.addLine(to: CGPoint(x: x + radius * 0.87, y: y + radius * 0.5))
                path.addLine(to: CGPoint(x: x - radius * 0.87, y: y + radius * 0.5))
                path.closeSubpath()
            }
            context.stroke(path, with: .color(glyphColor), style: style)
        }
    }
}
