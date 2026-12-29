import SwiftUI

extension View {
    /// Taps, on the devices that have a touch screen.
    @ViewBuilder func touchTap(_ action: @escaping () -> Void) -> some View {
        #if os(iOS)
        contentShape(Rectangle()).onTapGesture(perform: action)
        #else
        self
        #endif
    }

    /// Dragging across a view steps the selection: one step each time the finger has travelled `distance`, towards the
    /// cover being dragged into the middle.
    @ViewBuilder func stepDrag(vertical: Bool, distance: CGFloat, step: @escaping (Int) -> Void) -> some View {
        #if os(iOS)
        modifier(StepDrag(vertical: vertical, distance: max(distance, 1), step: step))
        #else
        self
        #endif
    }

    /// The drop shadow of all of Big Picture's text on the sky: dark on dark skies, a pale lift on the light ones.
    func textDrop(_ look: Look) -> some View { shadow(color: look.shadow.color, radius: 1.2 * dp, y: 1.5 * dp) }

    /// A raised panel: light upper-left edges, dark lower-right ones, like moulded plastic.
    func bevel(_ look: Look, radius: CGFloat = 10, depth: CGFloat = 3) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius * dp), d = depth * dp
        return background(
            shape.fill(look.panelEdge.color)
                .overlay(shape.fill(look.panelLight.color).padding([.trailing, .bottom], d))
                .overlay(shape.fill(LinearGradient(colors: [look.panelFill.color, look.panelDark.color], startPoint: .topLeading,
                                                   endPoint: .bottomTrailing)).padding(d)))
    }
}

#if os(iOS)
private struct StepDrag: ViewModifier {
    let vertical: Bool
    let distance: CGFloat
    let step: (Int) -> Void
    @State private var used = 0
    func body(content: Content) -> some View {
        content.contentShape(Rectangle()).gesture(
            DragGesture(minimumDistance: 8)
                .onChanged { drag in
                    let steps = Int((vertical ? drag.translation.height : drag.translation.width) / distance)
                    let moved = steps - used
                    used = steps
                    for _ in 0..<abs(moved) { step(moved > 0 ? -1 : 1) }
                }
                .onEnded { _ in used = 0 })
    }
}
#endif

/// The letter just jumped to with L2 or R2, in a panel each view puts beside its highlighted cover.
struct BPLetter: View {
    static let size = 72 * dp
    let letter: Character
    let shown: Bool
    let look: Look
    var body: some View {
        Text(String(letter))
            .font(.system(size: 42 * dp, weight: .black))
            .foregroundColor(look.panelInk.color)
            .shadow(color: .white.opacity(0.6), radius: 0, y: 1.2 * dp)
            .frame(width: Self.size, height: Self.size)
            .bevel(look, radius: 14, depth: 4)
            .scaleEffect(shown ? 1 : 0.8)
            .opacity(shown ? 1 : 0)
            .allowsHitTesting(false)
    }
}

// MARK: carousel

/// The games as cases in a row that slides as one: the highlighted case sits large in the middle, its disc sliding out
/// and spinning; the neighbours shrink, turn away and dim with distance.
struct BPCarousel: View {
    let games: [Game]
    let selected: Int
    let launching: Game?
    let area: CGSize
    let letter: BPLetter
    let flight: CoverFlight
    let tap: (Int) -> Void
    let step: (Int) -> Void
    @ObservedObject private var big = BigPicture.shared

    var body: some View {
        let side = min(min(area.height * 0.80, area.width * 0.30) * CGFloat(big.coverSize) / 100, area.height * 0.95)
        ZStack(alignment: .top) {
            Cases(position: Double(selected), games: games, selected: selected, launching: launching, side: side,
                  tilt: big.coverEffects, flight: flight, tap: tap)
                .animation(big.spring(0.86, 420), value: selected)
                .frame(width: area.width, height: area.height)
                .stepDrag(vertical: false, distance: side * 0.45, step: step)
            // Just above the highlighted cover, or over its top edge if there is no room above it.
            letter.padding(.top, max(0, (area.height - side) / 2 - BPLetter.size - 6 * dp))
        }
    }

    private struct Cases: View, Animatable {
        var position: Double
        let games: [Game]
        let selected: Int
        let launching: Game?
        let side: CGFloat
        let tilt: Bool
        let flight: CoverFlight
        let tap: (Int) -> Void
        var animatableData: Double {
            get { position }
            set { position = newValue }
        }

        var body: some View {
            ZStack {
                ForEach(window(position, 5, 5, games.count), id: \.self) { index in
                    let place = Place(distance: Double(index) - position, tilt: tilt)
                    BPCase(game: games[index], side: side, highlighted: index == selected, near: place.far < 1.6,
                           launching: index == selected && launching == games[index], flight: flight)
                        .touchTap { tap(index) }
                        .rotation3DEffect(.degrees(place.turn), axis: (x: 0, y: 1, z: 0), perspective: side / (1008 * dp))
                        .scaleEffect(place.scale)
                        .opacity(place.opacity)
                        .offset(x: place.offset * side)
                        .zIndex(-place.far)
                        .transition(.identity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }

        /// How a case stands some games away from the middle.
        private struct Place {
            let far, turn, opacity: Double
            let scale, offset: CGFloat
            init(distance: Double, tilt: Bool) {
                far = abs(distance)
                let first: Double = min(far, 1), rest: Double = max(far - 1, 0)
                turn = tilt ? -22 * min(max(distance, -1), 1) : 0
                let dim: Double = 0.24 * max(far - 0.4, 0)
                opacity = max(1 - dim, 0)
                scale = CGFloat(1 - 0.36 * first - 0.07 * rest)
                // Close neighbours sit just clear of the highlighted case; further ones bunch up.
                let reach: Double = first * 0.86 + rest * 0.52
                offset = CGFloat(distance < 0 ? -reach : reach)
            }
        }
    }
}

/// The games to draw around a position: `before` of them behind it, `after` ahead.
private func window(_ position: Double, _ before: Int, _ after: Int, _ count: Int) -> [Int] {
    let first = max(0, Int((position - Double(before)).rounded())), last = min(count - 1, Int((position + Double(after)).rounded()))
    return first <= last ? Array(first...last) : []
}

/// A game's cover in the carousel, with the disc that slides out from behind it.
private struct BPCase: View {
    let game: Game
    let side: CGFloat
    let highlighted: Bool
    let near: Bool
    let launching: Bool
    let flight: CoverFlight
    @ObservedObject private var big = BigPicture.shared

    var body: some View {
        ZStack {
            // Not with discs for covers: the cover is already the disc.
            if big.coverEffects && !big.discCovers && near {
                BPDisc(spinning: highlighted, fast: launching, speed: big.speed)
                    .frame(width: side * 0.9, height: side * 0.9)
                    .offset(x: highlighted ? side * 0.34 : 0)
                    .opacity(highlighted ? 1 : 0)
                    .animation(big.spring(0.8, 260), value: highlighted)
            }
            BPCover(game: game, side: side, highlighted: highlighted, flight: flight)
        }
        .frame(width: side, height: side)
        .scaleEffect(launching ? 1.08 : 1)
        .animation(big.ease(420), value: launching)
    }
}

/// One cover: just the box art, with no tile round it, or the game's disc with Covers on Disc. The highlighted one says
/// where it is, since the flight into the game's settings starts and lands there, and leaves its place empty meanwhile.
private struct BPCover: View {
    let game: Game
    let side: CGFloat
    let highlighted: Bool
    let flight: CoverFlight
    @ObservedObject private var big = BigPicture.shared
    @ObservedObject private var discs = LaunchBoxIndex.discs

    var body: some View {
        LaunchBoxPicture(url: big.discCovers ? discs.url(for: game) : nil, disc: true) { image in
            TimelineView(.animation(minimumInterval: nil, paused: !(highlighted && big.spinDiscs))) { timeline in
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fit)
                    .rotationEffect(highlighted && big.spinDiscs ? turn(timeline.date, seconds: 3 / big.speed) : .zero)
            }
        } waiting: {
            CoverView(game: game, cornerRadius: 6 * dp)
        }
        .frame(width: side, height: side)
        .opacity(highlighted && flight.hides(game) ? 0 : 1)
        .background {
            if highlighted {
                GeometryReader { proxy in
                    let frame = proxy.frame(in: .named("bigPicture"))
                    Color.clear
                        .onAppear { flight.place.game = game; flight.place.frame = frame }
                        .onChange(of: frame) { flight.place.game = game; flight.place.frame = $0 }
                }
            }
        }
    }
}

private func turn(_ date: Date, seconds: Double) -> Angle {
    .degrees((date.timeIntervalSinceReferenceDate / seconds).truncatingRemainder(dividingBy: 1) * 360)
}

/// A disc with a dark data side, a rainbow sheen, a clear hub and a real hole.
private struct BPDisc: View {
    let spinning: Bool
    let fast: Bool
    let speed: Double

    var body: some View {
        TimelineView(.animation(minimumInterval: nil, paused: !spinning)) { timeline in
            Face().rotationEffect(spinning ? turn(timeline.date, seconds: (fast ? 0.38 : 2.4) / speed) : .zero)
        }
    }

    private struct Face: View, Equatable {
        private static let dark = Gradient(colors: [0x14161C, 0x3B4352, 0x15171D, 0x2D3B4D, 0x14161C].map { Color(hex: $0) })
        private static let sheen = Gradient(colors: [
            Color(hex: 0xFF5FD2, alpha: 0), Color(hex: 0xFF5FD2, alpha: 0.4), Color(hex: 0x48C6FF, alpha: 0.4), Color(hex: 0x48C6FF, alpha: 0),
            Color(hex: 0x70FF9A, alpha: 0.4), Color(hex: 0xFFE25C, alpha: 0.4), Color(hex: 0xFFE25C, alpha: 0),
        ])
        var body: some View {
            Canvas { context, size in
                let r = min(size.width, size.height) / 2, c = CGPoint(x: size.width / 2, y: size.height / 2)
                func circle(_ radius: CGFloat) -> Path { Path(ellipseIn: CGRect(x: c.x - radius, y: c.y - radius, width: radius * 2, height: radius * 2)) }
                var ring = circle(r)
                ring.addPath(circle(r * 0.09))
                context.clip(to: ring, style: FillStyle(eoFill: true))
                context.fill(circle(r), with: .conicGradient(Self.dark, center: c))
                context.fill(circle(r), with: .conicGradient(Self.sheen, center: c))
                for k in 1...7 { context.stroke(circle(r * (0.42 + CGFloat(k) * 0.075)), with: .color(.white.opacity(0.05)), lineWidth: dp) }
                context.stroke(circle(r), with: .color(.white.opacity(0.18)), lineWidth: 2 * dp)
                context.fill(circle(r * 0.34), with: .color(Color(hex: 0xB8C3D2, alpha: 0.8)))
                context.fill(circle(r * 0.22), with: .color(Color(hex: 0x7E8A9B)))
            }
        }
    }
}

// MARK: wheel

/// Covers on a great arc curving down the right of the screen (or, mirrored, the left), the highlighted one large at the
/// middle of the arc and the rest shrinking and fading as they turn away round it; the game's details sit large on the
/// other side.
struct BPWheel: View {
    let games: [Game]
    let selected: Int
    let area: CGSize
    let onLeft: Bool
    let letter: BPLetter
    let flight: CoverFlight
    let tap: (Int) -> Void
    let step: (Int) -> Void
    @ObservedObject private var big = BigPicture.shared

    var body: some View {
        let side = min(min(area.height * 0.62, area.width * 0.26) * CGFloat(big.coverSize) / 100, area.height * 0.85)
        // A circle whose centre lies off the edge, so its nearest point to the middle (where the highlighted cover sits)
        // is about two-thirds of the way across.
        let radius = area.height * 0.95
        let highlight = area.width * (onLeft ? 0.30 : 0.70)
        let gap = side / 2 + 16 * dp
        ZStack(alignment: .topLeading) {
            BPDetails(game: games[selected], size: 34, lines: 3, logoHeight: 130, room: area.width * 0.5 - 8 * dp, logoRoom: area.width * 0.5 - 8 * dp,
                      alignment: onLeft ? .trailing : .leading)
                .padding(onLeft ? .trailing : .leading, 8 * dp)
                .frame(width: area.width, height: area.height, alignment: onLeft ? .trailing : .leading)
            Arc(position: Double(selected), games: games, selected: selected, side: side, radius: radius, highlight: highlight,
                middle: area.height / 2, mirror: onLeft ? -1 : 1, flight: flight, tap: tap)
                .animation(big.spring(0.86, 420), value: selected)
                .frame(width: area.width, height: area.height)
                .stepDrag(vertical: true, distance: side * 0.4, step: step)
            letter.position(x: onLeft ? highlight + gap + BPLetter.size / 2 : highlight - gap - BPLetter.size / 2, y: area.height / 2)
        }
    }

    private struct Arc: View, Animatable {
        var position: Double
        let games: [Game]
        let selected: Int
        let side, radius, highlight, middle, mirror: CGFloat
        let flight: CoverFlight
        let tap: (Int) -> Void
        var animatableData: Double {
            get { position }
            set { position = newValue }
        }

        var body: some View {
            ZStack {
                ForEach(window(position, 6, 6, games.count), id: \.self) { index in
                    let place = Place(distance: Double(index) - position)
                    BPCover(game: games[index], side: side, highlighted: index == selected, flight: flight)
                        .touchTap { tap(index) }
                        .scaleEffect(place.scale)
                        .opacity(place.opacity)
                        .position(x: highlight + mirror * radius * place.across, y: middle + radius * place.down)
                        .zIndex(-place.far)
                        .transition(.identity)
                }
            }
        }

        /// How a cover sits on the arc some games away from its middle; `across` and `down` are in radii.
        private struct Place {
            let far, opacity: Double
            let scale, across, down: CGFloat
            init(distance: Double) {
                far = abs(distance)
                let first: Double = min(far, 1), rest: Double = max(far - 1, 0)
                scale = CGFloat(max(1 - 0.42 * first - 0.08 * rest, 0.2))
                let dim: Double = 0.2 * max(far - 0.5, 0)
                opacity = max(1 - dim, 0)
                let angle: Double = distance * 0.30
                across = CGFloat(1 - cos(angle))
                down = CGFloat(sin(angle))
            }
        }
    }
}

// MARK: bottom row

/// The covers in one row along the bottom of the screen, the highlighted one large at the left end and the rest smaller
/// behind it, scrolling left past it as the selection moves on; the game's details sit large above the row.
struct BPRow: View {
    let games: [Game]
    let selected: Int
    let area: CGSize
    let letter: BPLetter
    let flight: CoverFlight
    let tap: (Int) -> Void
    let step: (Int) -> Void
    @ObservedObject private var big = BigPicture.shared
    private static let small: CGFloat = 0.72   // the other covers' size, against the highlighted one

    var body: some View {
        let side = min(min(area.height * 0.50, area.width * 0.19) * CGFloat(big.coverSize) / 100, area.height * 0.62)
        let edge = 14 * dp, gap = side * 0.07, bottom = area.height - edge
        ZStack(alignment: .topLeading) {
            BPDetails(game: games[selected], size: 38, lines: 2, logoHeight: 96, room: area.width * 0.8 - edge - 4 * dp,
                      logoRoom: (area.width * 0.8 - edge - 4 * dp) * 0.6, alignment: .leading)
                .padding(.leading, edge + 4 * dp)
                .padding(.top, 8 * dp)
            Line(position: Double(selected), games: games, selected: selected, width: area.width, side: side, gap: gap, edge: edge,
                 bottom: bottom, small: Self.small, flight: flight, tap: tap)
                .animation(big.spring(0.86, 420), value: selected)
                .frame(width: area.width, height: area.height)
                .stepDrag(vertical: false, distance: side * Self.small * 0.5, step: step)
            // Just right of the highlighted cover, over the smaller ones: above them there is only the title.
            letter.position(x: edge + side + gap + BPLetter.size / 2, y: bottom - side * Self.small / 2)
        }
    }

    private struct Line: View, Animatable {
        var position: Double
        let games: [Game]
        let selected: Int
        let width, side, gap, edge, bottom, small: CGFloat
        let flight: CoverFlight
        let tap: (Int) -> Void
        var animatableData: Double {
            get { position }
            set { position = newValue }
        }

        var body: some View {
            let pitch = side * small + gap
            ZStack {
                ForEach(window(position, 2, Int(width / pitch) + 2, games.count), id: \.self) { index in
                    let distance = CGFloat(Double(index) - position)
                    let scale: CGFloat = 1 - (1 - small) * min(abs(distance), 1)
                    let start = left(distance, pitch)
                    BPCover(game: games[index], side: side, highlighted: index == selected, flight: flight)
                        .touchTap { tap(index) }
                        .scaleEffect(scale, anchor: .bottomLeading)
                        // Covers scrolling off to the left fade out as they go.
                        .opacity(distance < 0 ? Double(max(1 + distance * 0.9, 0)) : 1)
                        .position(x: start + side / 2, y: bottom - side / 2)
                        .zIndex(-Double(abs(distance)))
                        .transition(.identity)
                }
            }
        }

        /// Covers past the highlighted one follow on at the small size; the one moving into (or out of) the big slot
        /// grows (or shrinks) as it goes.
        private func left(_ distance: CGFloat, _ pitch: CGFloat) -> CGFloat {
            guard distance >= 0 else { return edge + distance * pitch }
            let first: CGFloat = min(distance, 1) * (side + gap), rest: CGFloat = max(distance - 1, 0) * pitch
            return edge + first + rest
        }
    }
}

// MARK: text

/// The game's name, or its logo instead where it has one and logos are on. The name shows while the logo loads, and when
/// it fails. `logoHeight` is the logo's height at the default Logo size; with `fixedHeight` the name gets that height
/// too, so the layout around it stays the same either way.
private struct BPGameTitle: View {
    let game: Game
    let size: CGFloat
    let lines: Int
    let logoHeight: CGFloat
    let room: CGFloat
    let alignment: HorizontalAlignment
    var fixedHeight = false
    @ObservedObject private var big = BigPicture.shared
    @ObservedObject private var logos = LaunchBoxIndex.logos

    var body: some View {
        // Logo size scales the logo's room both ways; a bigger one may reach past the space the name has, on the side
        // away from its alignment.
        let scale = CGFloat(big.logoSize) / 100, height = logoHeight * dp * scale
        let box: Alignment = alignment == .leading ? .leading : alignment == .trailing ? .trailing : .center
        LaunchBoxPicture(url: big.showLogos ? logos.url(for: game) : nil, disc: false) { image in
            Image(uiImage: image).resizable().aspectRatio(contentMode: .fit)
                .frame(width: room * scale, height: height, alignment: box)
                .frame(width: room, height: height, alignment: box)
                .accessibilityLabel(game.title)
        } waiting: {
            Text(game.title)
                .font(.system(size: size * dp, weight: .heavy))
                .tracking(dp)
                .foregroundColor(big.shown.ink.color)
                .textDrop(big.shown)
                .multilineTextAlignment(alignment == .leading ? .leading : alignment == .trailing ? .trailing : .center)
                .lineLimit(lines)
                .minimumScaleFactor(0.6)
                .frame(width: room, height: fixedHeight ? height : nil, alignment: box)
        }
    }
}

/// The serial, where known; not the file type.
private struct BPSerial: View {
    let game: Game
    @ObservedObject private var big = BigPicture.shared
    @State private var serial = ""
    var body: some View {
        Text(serial.isEmpty ? " " : serial)
            .font(.system(size: 16 * dp, weight: .bold))
            .tracking(3 * dp)
            .foregroundColor(big.shown.inkSoft.color)
            .textDrop(big.shown)
            .lineLimit(1)
            .task(id: game.id) {
                let found = await CoverStore.shared.serial(for: game.url)
                if !Task.isCancelled { serial = found }
            }
    }
}

/// The wheel's and the row's details: the title or logo, and the serial under it.
private struct BPDetails: View {
    let game: Game
    let size: CGFloat
    let lines: Int
    let logoHeight: CGFloat
    let room: CGFloat
    let logoRoom: CGFloat
    let alignment: HorizontalAlignment
    var body: some View {
        VStack(alignment: alignment, spacing: 6 * dp) {
            BPGameTitle(game: game, size: size, lines: lines, logoHeight: logoHeight, room: logoRoom, alignment: alignment)
            BPSerial(game: game)
        }
        .frame(width: room, alignment: alignment == .trailing ? .trailing : .leading)
    }
}

/// Under the carousel. It is the same height for every game, so the cases above it never change size.
struct BPCaption: View {
    let game: Game
    let width: CGFloat
    @ObservedObject private var big = BigPicture.shared

    static func height(_ big: BigPicture) -> CGFloat {
        ((big.showLogos ? 64 * CGFloat(big.logoSize) / 100 : 42) + 4 + 20) * dp
    }

    var body: some View {
        VStack(spacing: 4 * dp) {
            BPGameTitle(game: game, size: 34, lines: 1, logoHeight: 64, room: min(width, 720 * dp), alignment: .center, fixedHeight: big.showLogos)
            BPSerial(game: game)
        }
        .frame(width: width, height: Self.height(big), alignment: .top)
    }
}

struct BPHeader: View {
    let look: Look
    let position: Int
    let count: Int
    var body: some View {
        HStack(spacing: 0) {
            Text("ARMSX1")
                .font(.system(size: 26 * dp, weight: .black)).tracking(5 * dp)
                .foregroundColor(look.panelInk.color)
                .shadow(color: .white.opacity(0.7), radius: 0, y: 0.8 * dp)
                .padding(.horizontal, 18 * dp).padding(.vertical, 8 * dp)
                .bevel(look, radius: 8)
                .layoutPriority(1)
            Text("BIG PICTURE")
                .font(.system(size: 18 * dp, weight: .bold)).tracking(4 * dp)
                .foregroundColor(look.inkSoft.color)
                .textDrop(look)
                .padding(.leading, 16 * dp)
            Spacer(minLength: 8 * dp)
            if count > 0 {
                Text("\(position) / \(count)")
                    .font(.system(size: 18 * dp, weight: .bold)).tracking(2 * dp)
                    .foregroundColor(look.inkSoft.color)
                    .textDrop(look)
                    .padding(.trailing, 22 * dp)
            }
            TimelineView(.periodic(from: .now, by: 15)) { timeline in
                Text(timeline.date, style: .time)
                    .font(.system(size: 22 * dp, weight: .heavy)).tracking(2 * dp)
                    .foregroundColor(look.ink.color)
                    .textDrop(look)
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.4)
        .environment(\.layoutDirection, .leftToRight)
    }
}

/// The look's name in a panel, with which shoulder goes which way.
struct BPLookBanner: View {
    let look: Look
    let name: String
    var body: some View {
        HStack(spacing: 18 * dp) {
            side("◀ L")
            Text(name.uppercased()).font(.system(size: 22 * dp, weight: .black)).tracking(4 * dp).foregroundColor(look.panelInk.color)
            side("R ▶")
        }
        .lineLimit(1)
        .padding(.horizontal, 22 * dp).padding(.vertical, 10 * dp)
        .bevel(look)
    }
    private func side(_ text: String) -> some View {
        Text(text).font(.system(size: 16 * dp, weight: .black)).tracking(2 * dp).foregroundColor(look.panelInk.opacity(0.7))
    }
}

struct BPEmptyPanel: View {
    let look: Look
    var body: some View {
        VStack(spacing: 8 * dp) {
            Text("No games yet").font(.system(size: 24 * dp, weight: .heavy)).foregroundColor(look.panelInk.color)
            Text("Open Settings and choose Add games.").font(.system(size: 16 * dp, weight: .bold)).foregroundColor(look.panelInk.opacity(0.82))
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, 36 * dp).padding(.vertical, 26 * dp)
        .bevel(look, radius: 12, depth: 4)
    }
}

/// The button hints along the bottom. Each is also a button for touch, doing what its pad button does, so Big Picture
/// can be used with no controller. One line where there is room; on a narrow screen they wrap onto a second.
struct BPHintBar: View {
    let look: Look
    let tap: (BigPictureInput.Button) -> Void
    var body: some View {
        WrappingRow(spacing: 16 * dp, lineSpacing: 8 * dp) {
            hint("A", 0x6FD08C, "Play", .a)
            hint("Y", 0x7FB2FF, "Game settings", .y)
            hint("X", 0x8FD3FF, "View", .x)
            hint("START", 0xE6A6FF, "Settings", .menu)
            hint("L2 R2", 0x7FE0D0, "A–Z", .r2)
            hint("L R", 0xC9A6FF, "Look", .r1)
        }
        .frame(maxWidth: .infinity)
    }

    private func hint(_ button: String, _ colour: UInt32, _ label: String, _ action: BigPictureInput.Button) -> some View {
        let shape = RoundedRectangle(cornerRadius: 14 * dp)
        return HStack(spacing: 7 * dp) {
            // A circle for one letter, a pill for "L R".
            Text(button)
                .font(.system(size: 13 * dp, weight: .black))
                .foregroundColor(Color(hex: colour))
                .padding(.horizontal, button.count > 1 ? 8 * dp : 0)
                .frame(minWidth: 28 * dp)
                .frame(height: 28 * dp)
                .background(shape.fill(look.panelInk.color))
                .overlay(shape.strokeBorder(Color(hex: colour), lineWidth: 2 * dp))
            Text(label.uppercased())
                .font(.system(size: 13 * dp, weight: .bold)).tracking(1.5 * dp)
                .foregroundColor(look.ink.color)
                .textDrop(look)
        }
        .lineLimit(1)
        .fixedSize()
        .padding(.trailing, 6 * dp)
        .touchTap { tap(action) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityAddTraits(.isButton)
    }
}

/// Views side by side, centred, going on to another line where they do not fit.
struct WrappingRow: SwiftUI.Layout {
    let spacing: CGFloat
    let lineSpacing: CGFloat

    private struct Line { var items: [(index: Int, size: CGSize)] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func lines(_ width: CGFloat, _ subviews: Subviews) -> [Line] {
        var lines = [Line()]
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            var line = lines[lines.count - 1]
            let wider = line.items.isEmpty ? size.width : line.width + spacing + size.width
            if !line.items.isEmpty && wider > width {
                lines.append(Line(items: [(index, size)], width: size.width, height: size.height))
            } else {
                line.items.append((index, size))
                line.width = wider
                line.height = max(line.height, size.height)
                lines[lines.count - 1] = line
            }
        }
        return lines
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let all = lines(proposal.width ?? .infinity, subviews)
        return CGSize(width: all.map(\.width).max() ?? 0,
                      height: all.reduce(CGFloat(0)) { $0 + $1.height } + lineSpacing * CGFloat(all.count - 1))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for line in lines(bounds.width + 0.5, subviews) {
            var x = bounds.midX - line.width / 2
            for item in line.items {
                subviews[item.index].place(at: CGPoint(x: x, y: y + (line.height - item.size.height) / 2), proposal: ProposedViewSize(item.size))
                x += item.size.width + spacing
            }
            y += line.height + lineSpacing
        }
    }
}
