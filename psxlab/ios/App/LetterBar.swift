import SwiftUI

/// Where each letter starts in a title-sorted library (ui/home/LetterBar.kt). Entry 0 is "#": digits, symbols
/// and other scripts.
enum LetterIndex {
    static let letters = Array("#ABCDEFGHIJKLMNOPQRSTUVWXYZ")

    static func slot(of title: String) -> Int {
        guard let first = title.first(where: { !$0.isWhitespace }) else { return 0 }
        let plain = String(first).folding(options: .diacriticInsensitive, locale: nil).uppercased()
        return plain.first.flatMap { letters.dropFirst().firstIndex(of: $0) } ?? 0
    }

    /// The first game per letter in title-sorted `games`. Empty with a single letter: there is nowhere to jump to.
    static func build(_ games: [Game]) -> [Int: Game] {
        var starts: [Int: Game] = [:]
        for game in games {
            let slot = Self.slot(of: game.name)
            if starts[slot] == nil { starts[slot] = game }
        }
        return starts.count < 2 ? [:] : starts
    }

    /// A letter with no games goes to the next one that has some, or the last before it.
    static func resolve(_ starts: [Int: Game], _ slot: Int) -> Int? {
        starts.keys.filter { $0 >= slot }.min() ?? starts.keys.filter { $0 < slot }.max()
    }

    /// Print every nth letter when the bar is too short for all of them; touch still reaches each one.
    static func labelStep(height: CGFloat, minLabel: CGFloat) -> Int {
        var step = 1
        while step < letters.count, height / CGFloat(letters.count) * CGFloat(step) < minLabel { step += 1 }
        return step
    }
}

/// The A-Z bar beside the library: tap or drag to jump, or on the Apple TV move onto a letter and press it.
struct LetterBar: View {
    let starts: [Int: Game]
    /// The letter the shoulder buttons just went to, shown for a moment.
    var flash: Int?
    let jump: (Game) -> Void
    static let width: CGFloat = Platform.isTV ? 52 : 26

    #if os(tvOS)
    var body: some View {
        VStack(spacing: 0) {
            ForEach(LetterIndex.letters.indices, id: \.self) { slot in
                if let game = starts[slot] {
                    Button { jump(game) } label: { Text(String(LetterIndex.letters[slot])) }
                        .buttonStyle(LetterButtonStyle(lit: slot == flash))
                        .accessibilityLabel("Jump to \(String(LetterIndex.letters[slot]))")
                } else {
                    Text(String(LetterIndex.letters[slot]))
                        .font(.system(size: 20, weight: .semibold))
                        .foregroundColor(Arms.text.opacity(0.3))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .frame(width: Self.width)
        .background(RoundedRectangle(cornerRadius: 20).fill(Arms.surface.opacity(0.45)))
        .focusSection()
    }
    #else
    @State private var touched: Int?

    var body: some View {
        GeometryReader { proxy in
            let slotHeight = proxy.size.height / CGFloat(LetterIndex.letters.count)
            let step = LetterIndex.labelStep(height: proxy.size.height, minLabel: 10)
            let shown = touched ?? flash
            VStack(spacing: 0) {
                ForEach(LetterIndex.letters.indices, id: \.self) { slot in
                    ZStack {
                        if slot % step == 0 {
                            Text(String(LetterIndex.letters[slot]))
                                .font(.system(size: min(12, slotHeight * CGFloat(step) * 0.72), weight: slot == shown ? .black : .semibold))
                                .foregroundColor(slot == shown ? Arms.primary : Arms.text.opacity(starts[slot] == nil ? 0.3 : 1))
                                .fixedSize()
                        }
                    }
                    .frame(width: Self.width, height: slotHeight)
                }
            }
            .background(RoundedRectangle(cornerRadius: 13).fill(Arms.surface.opacity(shown == nil ? 0.45 : 0.85)))
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { select(y: $0.location.y, height: proxy.size.height) }
                .onEnded { _ in touched = nil })
            .overlay(alignment: .topLeading) {
                // The finger hides the letter under it, so show it beside the bar.
                if let shown {
                    Text(String(LetterIndex.letters[shown]))
                        .font(.system(size: 28, weight: .black))
                        .foregroundColor(Arms.background)
                        .frame(width: 56, height: 56)
                        .background(RoundedRectangle(cornerRadius: 18).fill(Arms.primary))
                        .offset(x: -66, y: min(max(0, slotHeight * (CGFloat(shown) + 0.5) - 28), max(0, proxy.size.height - 56)))
                        .allowsHitTesting(false)
                }
            }
        }
        .frame(width: Self.width)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Jump to a letter")
    }

    private func select(y: CGFloat, height: CGFloat) {
        guard height > 0 else { return }
        let wanted = min(max(0, Int(y / height * CGFloat(LetterIndex.letters.count))), LetterIndex.letters.count - 1)
        guard let slot = LetterIndex.resolve(starts, wanted), slot != touched, let game = starts[slot] else { return }
        touched = slot
        jump(game)
    }
    #endif
}

#if os(tvOS)
private struct LetterButtonStyle: ButtonStyle {
    let lit: Bool
    func makeBody(configuration: Configuration) -> some View { Letter(configuration: configuration, lit: lit) }
    private struct Letter: View {
        let configuration: ButtonStyleConfiguration
        let lit: Bool
        @Environment(\.isFocused) private var focused
        var body: some View {
            configuration.label
                .font(.system(size: 20, weight: focused || lit ? .black : .semibold))
                .foregroundColor(focused ? Arms.background : lit ? Arms.primary : Arms.text)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(RoundedRectangle(cornerRadius: 10).fill(focused ? Arms.primary : .clear))
                .scaleEffect(focused ? 1.25 : 1)
        }
    }
}
#endif
