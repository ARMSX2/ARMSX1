import SwiftUI

/// Draws the shape lists the C++ drawing code makes (see BigPictureArt.h) into a SwiftUI canvas.
enum BPShapes {
    static func draw(_ list: UnsafePointer<Float>, _ count: Int32, in context: inout GraphicsContext, size: CGSize) {
        var reader = Reader(list: list, count: Int(count))
        let base = context.transform
        while reader.more {
            switch reader.int() {
            case 0:
                let a = reader.next(), b = reader.next(), c = reader.next(), d = reader.next()
                let tx = reader.next(), ty = reader.next()
                context.transform = CGAffineTransform(a: a, b: b, c: c, d: d, tx: tx, ty: ty).concatenating(base)
            case 1:
                let path = reader.path()
                let paint = reader.paint()
                let width = reader.next()
                if width == 0 {
                    context.fill(path, with: paint)
                } else {
                    let round = reader.next() > 0
                    let dash = reader.next(), gap = reader.next()
                    context.stroke(path, with: paint, style: StrokeStyle(lineWidth: width, lineCap: round ? .round : .butt,
                                                                         dash: dash > 0 ? [dash, gap] : []))
                }
            case 2:
                let y = reader.next(), textSize = reader.next()
                happyNewYear(y: y, textSize: textSize, shift: reader.int(), in: context, width: size.width)
            default:
                return
            }
        }
        context.transform = base
    }

    private static let party: [UInt32] = [0xFF5252, 0xFFAB40, 0xFFEB3B, 0x69F0AE, 0x40C4FF, 0x7C4DFF, 0xFF4081]

    /// Big bold letters, each a different bright colour with a soft glow, the colours shimmering along the word.
    private static func happyNewYear(y: CGFloat, textSize: CGFloat, shift: Int, in context: GraphicsContext, width: CGFloat) {
        let letters: [(GraphicsContext.ResolvedText, CGSize, Color)] = "Happy New Year".enumerated().map { index, letter in
            let colour = Color(hex: party[(index + shift) % party.count])
            let text = context.resolve(Text(String(letter)).font(.system(size: textSize, weight: .bold)).foregroundColor(colour))
            return (text, text.measure(in: CGSize(width: 1000, height: 1000)), colour)
        }
        let spacing = textSize * 0.04
        let total = letters.reduce(CGFloat(0)) { $0 + $1.1.width + spacing }
        var x = (width - total) / 2
        for (text, size, colour) in letters {
            let place = CGPoint(x: x, y: y - text.firstBaseline(in: size))
            var glowing = context
            glowing.addFilter(.shadow(color: colour, radius: textSize * 0.15))
            glowing.draw(text, at: place, anchor: .topLeading)
            x += size.width + spacing
        }
    }

    private struct Reader {
        let list: UnsafePointer<Float>
        let count: Int
        var at = 0
        init(list: UnsafePointer<Float>, count: Int) { self.list = list; self.count = count }

        var more: Bool { at < count }
        mutating func next() -> CGFloat {
            guard at < count else { return 0 }
            defer { at += 1 }
            return CGFloat(list[at])
        }
        mutating func int() -> Int { Int(next()) }
        mutating func point() -> CGPoint {
            let x = next()
            return CGPoint(x: x, y: next())
        }
        mutating func rect() -> CGRect {
            let origin = point(), width = next()
            return CGRect(origin: origin, size: CGSize(width: width, height: next()))
        }
        mutating func colour() -> Color {
            let r = next(), g = next(), b = next(), a = next()
            return Color(.sRGB, red: Double(r), green: Double(g), blue: Double(b), opacity: Double(a))
        }
        mutating func gradient() -> Gradient {
            let stops = int()
            return Gradient(colors: (0..<stops).map { _ in colour() })
        }

        mutating func path() -> Path {
            switch int() {
            case 0:
                var path = Path()
                for _ in 0..<int() {
                    switch int() {
                    case 0: path.move(to: point())
                    case 1: path.addLine(to: point())
                    case 2:
                        let control = point()
                        path.addQuadCurve(to: point(), control: control)
                    case 3:
                        let first = point(), second = point()
                        path.addCurve(to: point(), control1: first, control2: second)
                    default: path.closeSubpath()
                    }
                }
                return path
            case 1: return Path(rect())
            case 2:
                let box = rect()
                return Path(roundedRect: box, cornerRadius: next())
            default: return Path(ellipseIn: rect())
            }
        }

        mutating func paint() -> GraphicsContext.Shading {
            switch int() {
            case 0: return .color(colour())
            case 1:
                let start = point(), end = point()
                return .linearGradient(gradient(), startPoint: start, endPoint: end)
            default:
                let centre = point(), radius = next()
                return .radialGradient(gradient(), center: centre, startRadius: 0, endRadius: radius)
            }
        }
    }
}

/// The moving layer over a look's sky. It runs from one clock, so two copies on screen (Big Picture and its settings
/// drawer) show the same frame.
struct DecorLayer: View {
    let decor: Int32
    let tint: BPColor
    let moving: Bool
    let paused: Bool
    let speed: Double
    private static let start = Date()
    /// Seconds for one loop of each layer, in the order of BigPictureArt.h.
    private static let loops: [Double] = [42, 60, 2.4, 18, 24, 4.2, 30, 20, 26, 30, 14, 22, 24, 20]

    var body: some View {
        if moving {
            TimelineView(.animation(minimumInterval: nil, paused: paused)) { timeline in
                let seconds = timeline.date.timeIntervalSince(Self.start) * speed
                let swing = (seconds / 42).truncatingRemainder(dividingBy: 2)
                canvas(sway: swing > 1 ? 2 - swing : swing,
                       loop: (seconds / Self.loops[Int(decor)]).truncatingRemainder(dividingBy: 1))
            }
        } else {
            canvas(sway: 0.5, loop: 0.37)   // one still frame: early in each loop, with fireworks mid-burst
        }
    }

    private func canvas(sway: Double, loop: Double) -> some View {
        let decor = decor, tint = tint
        return Canvas(rendersAsynchronously: true) { context, size in
            guard size.width > 0, size.height > 0 else { return }
            var count: Int32 = 0
            if let list = BPDecorFrame(decor, Float(tint.r), Float(tint.g), Float(tint.b), Float(sway), Float(loop),
                                       Float(size.width), Float(size.height), Float(dp), &count) {
                BPShapes.draw(list, count, in: &context, size: size)
            }
        }
    }
}

/// The look's sky, its moving layer (cross-fading when the look changes), a soft glow behind the cases, and scanlines on
/// the looks that have them. All drawn; no image assets.
struct BigPictureBackdrop: View {
    let look: Look
    let moving: Bool
    let paused: Bool
    let speed: Double
    @Environment(\.displayScale) private var displayScale

    var body: some View {
        ZStack {
            LinearGradient(stops: [.init(color: look.skyTop.color, location: 0), .init(color: look.skyMid.color, location: 0.55),
                                   .init(color: look.skyLow.color, location: 1)], startPoint: .top, endPoint: .bottom)
            ZStack {
                DecorLayer(decor: look.decor, tint: look.decorTint, moving: moving, paused: paused, speed: speed)
                    .id(look.decor)
                    .transition(.opacity)
            }
            .animation(.timingCurve(0.4, 0, 0.2, 1, duration: 0.45), value: look.decor)
            GeometryReader { area in
                RadialGradient(colors: [look.glow.opacity(0.16), look.glow.opacity(0)], center: UnitPoint(x: 0.5, y: 0.52),
                               startRadius: 0, endRadius: max(1, area.size.width * 0.45))
            }
            if look.scanlines { Scanlines(line: 1 / displayScale) }
        }
        .allowsHitTesting(false)
    }
}

private struct Scanlines: View {
    let line: CGFloat
    var body: some View {
        Canvas { context, size in
            var lines = Path()
            for y in stride(from: 0, to: size.height, by: 3 * dp) { lines.addRect(CGRect(x: 0, y: y, width: size.width, height: line)) }
            context.fill(lines, with: .color(.black.opacity(0.10)))
        }
    }
}

/// A still picture of a look, as Big Picture would show it: drawn at a small screen's proportions, then scaled to fill
/// the space, so snow, lights and flames keep their proportions.
struct LookPicture: View {
    let look: Look
    var body: some View {
        Canvas { context, size in
            let scale = max(size.width / 640, size.height / 360)
            context.translateBy(x: (size.width - 640 * scale) / 2, y: (size.height - 360 * scale) / 2)
            context.scaleBy(x: scale, y: scale)
            var count: Int32 = 0
            if let list = BPLookPicture(look.decor, look.decorTint.argb, look.skyTop.argb, look.skyMid.argb, look.skyLow.argb,
                                        look.panelLight.argb, look.panelDark.argb, look.panelEdge.argb, look.panelFill.argb,
                                        look.glow.argb, look.scanlines ? 1 : 0, 640, 360, 1, &count) {
                BPShapes.draw(list, count, in: &context, size: CGSize(width: 640, height: 360))
            }
        }
        .clipped()
        .allowsHitTesting(false)
    }
}
