import SwiftUI

/// Android lays Big Picture out in dp; a television's screen is 960 dp wide, half of tvOS's 1920 points.
let dp: CGFloat = Platform.isTV ? 2 : 1

/// Big Picture's settings and the look on screen, as Android keeps them (BigPicturePreferences, AnimationPreferences),
/// under the same names.
final class BigPicture: ObservableObject {
    static let shared = BigPicture()

    /// Big Picture's views, in the order X steps through them. The wheel comes twice: curving down the right of the
    /// screen, then down the left.
    enum Layout: String, CaseIterable {
        case carousel, wheel, wheelLeft, row
        var isWheel: Bool { self == .wheel || self == .wheelLeft }
        var name: String {
            switch self {
            case .carousel: return "Carousel"
            case .wheel: return "Wheel"
            case .wheelLeft: return "Wheel, left"
            case .row: return "Row"
            }
        }
    }

    /// The sizes Box art size and Logo size offer, in percent of each view's own size.
    static let sizes = [70, 85, 100, 115, 130]
    private static let store = UserDefaults.standard

    /// Big Picture is on screen instead of the library. Remembered, so an app closed in Big Picture opens there again.
    @Published private(set) var isOpen: Bool
    @Published var startIn: Bool { didSet { save(startIn, "startIn") } }
    @Published var showHints: Bool { didSet { save(showHints, "showHints") } }
    @Published var layout: Layout { didSet { save(layout.rawValue, "view") } }
    /// Each game's logo in place of its name, where there is one.
    @Published var showLogos: Bool { didSet { save(showLogos, "showLogos") } }
    /// Each game's disc in place of its box, for the games LaunchBox has a disc picture of.
    @Published var discCovers: Bool { didSet { save(discCovers ? "disc" : "box", "covers") } }
    @Published var coverSize: Int { didSet { save(coverSize, "coverSize") } }
    @Published var logoSize: Int { didSet { save(logoSize, "logoSize") } }

    // Settings > Customisation > Animations.
    @Published var backgroundMotion: Bool { didSet { save(backgroundMotion, "backgroundMotion", "ui.anim.") } }
    @Published var coverEffects: Bool { didSet { save(coverEffects, "coverEffects", "ui.anim.") } }
    @Published var coverFlight: Bool { didSet { save(coverFlight, "coverFlight", "ui.anim.") } }
    @Published var spinDiscs: Bool { didSet { save(spinDiscs, "spinDiscs", "ui.anim.") } }
    @Published var screenTransitions: Bool { didSet { save(screenTransitions, "screenTransitions", "ui.anim.") } }
    /// Percent: 200 is twice as fast, 50 half as fast.
    @Published var speedPercent: Int { didSet { save(speedPercent, "speedPercent", "ui.anim.") } }

    /// Which of `Look.all` is chosen (or put up for today's holiday).
    @Published private(set) var lookIndex: Int
    /// The look on screen right now; midway between two while one fades into the next.
    @Published private(set) var shown: Look
    /// The look's name shows for a moment after L or R.
    @Published private(set) var lookBanner = false

    /// On a holiday's dates Big Picture shows that holiday's look, then goes back to the one chosen. The chosen look is
    /// never overwritten; a look picked by hand wins for the rest of that holiday, restarts included.
    @Published private(set) var holidayLooks: Bool
    @Published private(set) var holidayToday: String?
    private var pickedByHand = false
    private var blend: Task<Void, Never>?
    private var banner: Task<Void, Never>?

    private init() {
        let store = Self.store
        func on(_ key: String, _ standard: Bool, _ group: String = "ui.bigPicture.") -> Bool {
            store.object(forKey: group + key) == nil ? standard : store.bool(forKey: group + key)
        }
        func percent(_ key: String) -> Int {
            store.object(forKey: "ui.bigPicture." + key) == nil ? 100 : min(max(store.integer(forKey: "ui.bigPicture." + key), Self.sizes[0]), Self.sizes[4])
        }
        startIn = on("startIn", false)
        isOpen = on("startIn", false) || on("wasOpen", false)
        showHints = on("showHints", true)
        layout = Layout(rawValue: store.string(forKey: "ui.bigPicture.view") ?? "") ?? .carousel
        showLogos = on("showLogos", true)
        discCovers = store.string(forKey: "ui.bigPicture.covers") == "disc"
        coverSize = percent("coverSize")
        logoSize = percent("logoSize")
        backgroundMotion = on("backgroundMotion", true, "ui.anim.")
        coverEffects = on("coverEffects", true, "ui.anim.")
        coverFlight = on("coverFlight", true, "ui.anim.")
        spinDiscs = on("spinDiscs", false, "ui.anim.")
        screenTransitions = on("screenTransitions", true, "ui.anim.")
        speedPercent = min(max(store.object(forKey: "ui.anim.speedPercent") as? Int ?? 100, 50), 200)
        holidayLooks = on("holidayLooks", true)
        lookIndex = 0
        shown = Look.all[0]
        refreshHoliday()
        shown = Look.all[lookIndex]
    }

    private func save(_ value: Any, _ key: String, _ group: String = "ui.bigPicture.") { Self.store.set(value, forKey: group + key) }

    func open() {
        refreshHoliday()
        shown = Look.all[lookIndex]
        isOpen = true
        save(true, "wasOpen")
    }

    func exit() {
        isOpen = false
        lookBanner = false
        save(false, "wasOpen")
    }

    var speed: Double { Double(speedPercent) / 100 }

    /// Android's standard easing over some milliseconds, at the chosen animation speed.
    func ease(_ milliseconds: Double) -> Animation { .timingCurve(0.4, 0, 0.2, 1, duration: milliseconds / 1000 / speed) }

    /// Android's spring(dampingRatio, stiffness), at the chosen animation speed.
    func spring(_ damping: Double, _ stiffness: Double) -> Animation {
        .interpolatingSpring(mass: 1, stiffness: stiffness, damping: 2 * damping * stiffness.squareRoot()).speed(speed)
    }

    func wait(_ milliseconds: Double) async throws { try await Task.sleep(nanoseconds: UInt64(milliseconds / speed * 1_000_000)) }

    func nextLayout() {
        let all = Layout.allCases
        layout = all[((all.firstIndex(of: layout) ?? 0) + 1) % all.count]
    }

    // MARK: looks

    private var savedLook: Int { Look.index(of: Self.store.string(forKey: "ui.bigPicture.look")) }

    /// L / R: on to another look, blending in from whatever is on screen (even mid-blend).
    func cycleLook(_ step: Int) {
        let count = Look.all.count
        pick(((lookIndex + step) % count + count) % count)
        blendIn()
        banner?.cancel()
        lookBanner = true
        banner = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled { self?.lookBanner = false }
        }
    }

    /// Settings > Themes: choose a look directly. It shows at once, so the page recolours straight away.
    func selectLook(_ index: Int) {
        guard index != lookIndex, Look.all.indices.contains(index) else { return }
        pick(index)
        blend?.cancel()
        shown = Look.all[index]
    }

    private func pick(_ index: Int) {
        if !pickedByHand { skipTodaysHoliday() }
        pickedByHand = true
        holidayToday = nil
        lookIndex = index
        save(Look.all[index].key, "look")
    }

    private func blendIn() {
        blend?.cancel()
        let from = shown, to = Look.all[lookIndex], length = 0.45 / speed
        blend = Task { @MainActor [weak self] in
            let start = Date()
            while !Task.isCancelled {
                let t = Date().timeIntervalSince(start) / length
                guard t < 1 else { break }
                self?.shown = from.blended(to: to, t * t * (3 - 2 * t))
                try? await Task.sleep(nanoseconds: 16_000_000)
            }
            if !Task.isCancelled { self?.shown = to }
        }
    }

    // MARK: holidays

    /// Puts today's holiday look up (or takes it down once the holiday is over), unless a look was picked by hand since
    /// the app opened. Called at start and whenever Big Picture opens.
    func refreshHoliday() {
        guard !pickedByHand else { return }
        let today = BigPictureHolidays.Day.today
        var holiday = holidayLooks ? BigPictureHolidays.look(for: today) : nil
        if let name = holiday, skipped(name, today) { holiday = nil }
        holidayToday = holiday
        lookIndex = holiday.map { Look.index(of: $0) } ?? savedLook
    }

    func setHolidayLooks(_ on: Bool) {
        holidayLooks = on
        save(on, "holidayLooks")
        Self.store.removeObject(forKey: "ui.bigPicture.holidaySkipped")
        pickedByHand = false
        refreshHoliday()
        blend?.cancel()
        shown = Look.all[lookIndex]
    }

    /// Remembers that today's holiday look was turned down by picking another by hand, as "<holiday>|<date>".
    private func skipTodaysHoliday() {
        let today = BigPictureHolidays.Day.today
        if holidayLooks, let holiday = BigPictureHolidays.look(for: today) {
            save(holiday + "|" + today.text, "holidaySkipped")
        } else {
            Self.store.removeObject(forKey: "ui.bigPicture.holidaySkipped")
        }
    }

    private func skipped(_ holiday: String, _ today: BigPictureHolidays.Day) -> Bool {
        let parts = (Self.store.string(forKey: "ui.bigPicture.holidaySkipped") ?? "").components(separatedBy: "|")
        guard parts.count == 2, parts[0] == holiday, let day = BigPictureHolidays.Day(parts[1]) else { return false }
        // A holiday lasts days, not months, so the same holiday next year shows again.
        return (0...45).contains(today.number - day.number)
    }
}

extension Game {
    /// The name without its bracketed tags ("(USA)", "[SLUS-00594]"), as Big Picture shows it.
    var title: String {
        let plain = name.replacingOccurrences(of: #"\s*[\(\[][^\)\]]*[\)\]]"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
        return plain.isEmpty ? name : plain
    }

    /// The letter the game files under for L2 / R2: '#' (which comes first) for digits and anything else.
    var indexLetter: Character {
        guard let first = title.first(where: { $0.isLetter || $0.isNumber }),
              let letter = String(first).uppercased().first, ("A"..."Z").contains(letter), letter.isASCII else { return "#" }
        return letter
    }
}
