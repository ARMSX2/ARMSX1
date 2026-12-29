import GameController
import SwiftUI

/// The shoulder buttons of every controller while the library is shown: R1 is a step to the next letter, L1 a step
/// back. It listens to those two buttons themselves, not to the whole controller: that handler is the game's
/// (ControllerInput), and each would otherwise replace the other's.
final class LibraryShoulders: ObservableObject {
    struct Press: Equatable {
        var count = 0
        var step = 0
    }
    @Published private(set) var press = Press()
    private var observers: [NSObjectProtocol] = []

    init() {
        observers.append(NotificationCenter.default.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { [weak self] _ in
            self?.attach()
        })
        attach()
    }

    deinit { observers.forEach(NotificationCenter.default.removeObserver) }

    private func attach() {
        for controller in GCController.controllers() {
            for (name, step) in [("Left Shoulder", -1), ("Right Shoulder", 1)] {
                controller.physicalInputProfile.buttons[name]?.pressedChangedHandler = { [weak self] _, _, down in
                    guard down else { return }
                    DispatchQueue.main.async {
                        guard let self else { return }
                        self.press = Press(count: self.press.count + 1, step: step)
                    }
                }
            }
        }
    }
}

/// Where the library is in the alphabet. A plain object: keeping it up to date while scrolling redraws nothing.
final class LetterWalk {
    /// The cards on screen, by list id, in the scroll view's coordinates.
    var frames: [String: CGRect] = [:]
    /// The letter of the last jump. It holds until the list is moved some other way: a letter that starts in the
    /// middle of a row, or too near the end to reach the top, cannot be told from what is on screen.
    private var slot: Int?
    private var landed: String?
    private var settling = false
    private(set) var jumps = 0

    /// The first card of the top row that is at least half visible.
    var top: String? {
        let shown = frames.filter { $0.value.midY > 0 }
        guard let row = shown.values.map(\.minY).min() else { return nil }
        return shown.filter { $0.value.minY < row + 1 }.min { $0.value.minX < $1.value.minX }?.key
    }

    func jumped(to slot: Int) {
        self.slot = slot
        settling = true
        jumps += 1
    }

    /// The list has come to rest after a jump, with `place` at the top (or in focus).
    func settled(at place: String?) {
        landed = place
        settling = false
    }

    /// The first game of the next letter, or going back, of this letter and then of the one before. Nil at the ends.
    func target(from place: String?, in games: [Game], _ starts: [Int: Game], step: Int) -> Game? {
        let here: Int
        var atStart = true
        if let slot, starts[slot] != nil, settling || place == landed {
            here = slot
        } else {
            guard let game = games.first(where: { $0.listID == place }) ?? games.first else { return nil }
            here = LetterIndex.slot(of: game.name)
            atStart = starts[here] == game
        }
        if step > 0 { return starts.keys.filter { $0 > here }.min().flatMap { starts[$0] } }
        if !atStart { return starts[here] }
        return starts.keys.filter { $0 < here }.max().flatMap { starts[$0] }
    }
}

struct CardFrames: PreferenceKey {
    static var defaultValue: [String: CGRect] = [:]
    static func reduce(value: inout [String: CGRect], nextValue: () -> [String: CGRect]) {
        value.merge(nextValue()) { $1 }
    }
}
