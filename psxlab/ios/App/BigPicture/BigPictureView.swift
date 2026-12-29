import SwiftUI

/// Big Picture: the full-screen library for a controller, the same as Android's (ui/bigpicture/BigPictureScreen.kt). The
/// games as a carousel, a wheel down either side or a row along the bottom, over one of fourteen looks.
struct BigPictureView: View {
    let games: [Game]
    /// Nothing is open over Big Picture: the controls are its own.
    let active: Bool
    /// A game is running or the app is in the background: no music, no moving background.
    let quiet: Bool
    let play: (Game) -> Void
    let addGames: () -> Void

    @ObservedObject private var big = BigPicture.shared
    @ObservedObject private var music = BigPictureMusic.shared
    @ObservedObject private var logos = LaunchBoxIndex.logos
    @ObservedObject private var discs = LaunchBoxIndex.discs
    @StateObject private var input = BigPictureInput()
    @StateObject private var settings = BPSettings()
    @State private var selected = 0
    @State private var launching: Game?
    @State private var dark = false
    @State private var letter: Character = "#"
    @State private var letterShown = false
    @State private var letterTimer: Task<Void, Never>?
    @State private var flight = CoverFlight()
    @State private var travel: Task<Void, Never>?

    /// How far Up and Down jump (Left and Right step one game).
    private static let jump = 5

    var body: some View {
        GeometryReader { screen in
            let size = screen.size
            ZStack(alignment: .topLeading) {
                #if os(tvOS)
                if active { RemoteCatcher() }
                #endif
                backdrop.ignoresSafeArea()
                VStack(spacing: 0) {
                    BPHeader(look: big.shown, position: games.isEmpty ? 0 : selected + 1, count: games.count)
                    GeometryReader { room in main(room.size) }
                    // The hints can be hidden. With no controller they show anyway: they are the only buttons a touch
                    // player has.
                    if big.showHints || !input.padConnected { BPHintBar(look: big.shown, tap: tapped) }
                }
                .padding(.horizontal, 28 * dp)
                .padding(.vertical, 18 * dp)
                .frame(width: size.width, height: size.height)
                if big.lookBanner {
                    BPLookBanner(look: big.shown, name: Look.all[big.lookIndex].name)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 78 * dp)
                        .transition(.opacity)
                }
                if let target = settings.target {
                    BPSettingsView(settings: settings, touch: !input.padConnected && !Platform.isTV, dockedCover: flight.game != nil) { backdrop }
                        .frame(width: size.width, height: size.height)
                        .transition(drawer(for: target) ? .move(edge: .leading) : big.screenTransitions ? .opacity.combined(with: .scale(scale: 0.98)) : .identity)
                        .zIndex(2)
                }
                if let game = flight.game {
                    FlyingCover(progress: flight.progress, game: game, from: flight.start(in: size), lift: 28 * dp)
                        .zIndex(3)
                        .allowsHitTesting(false)
                }
                Color.black.opacity(dark ? 1 : 0).ignoresSafeArea().allowsHitTesting(launching != nil).zIndex(4)
            }
            .animation(big.ease(big.lookBanner ? 160 : 320), value: big.lookBanner)
            .coordinateSpace(name: "bigPicture")
        }
        .ignoresSafeArea(edges: Platform.isTV ? .all : [])
        .preferredColorScheme(big.shown.ink.luminance < 0.5 ? .light : .dark)
        .hidesSystemOverlays()
        .onAppear(perform: arrive)
        .onDisappear {
            input.running = false
            input.pressed = nil
            travel?.cancel()
            BigPictureMusic.shared.play(nil)
        }
        .onChange(of: active) { input.running = $0 }
        .onChange(of: quiet) { _ in playMusic() }
        .onChange(of: big.lookIndex) { _ in playMusic() }
        .onChange(of: settings.target) { input.inSettings = $0 != nil }
        .onChange(of: games) { list in selected = min(selected, max(0, list.count - 1)) }
        .onChange(of: big.showLogos) { if $0 { logos.preload() } }
        .onChange(of: big.discCovers) { if $0 { discs.preload() } }
        .task(id: Prefetch(place: selected, logos: big.showLogos && logos.isReady, discs: big.discCovers && discs.isReady)) { await prefetch() }
    }

    private var backdrop: BigPictureBackdrop {
        BigPictureBackdrop(look: big.shown, moving: big.backgroundMotion, paused: quiet, speed: big.speed)
    }

    /// The four views. They share the height with a little air above and below, as on Android: 0.6 to 5 to 0.6.
    @ViewBuilder private func main(_ room: CGSize) -> some View {
        let caption = games.isEmpty || big.layout != .carousel ? 0 : BPCaption.height(big) + 14 * dp
        let area = CGSize(width: room.width, height: max(1, (room.height - caption) * 5 / 6.2))
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            if games.isEmpty {
                BPEmptyPanel(look: big.shown).frame(width: area.width, height: area.height)
            } else {
                let place = min(selected, games.count - 1)
                Group {
                    switch big.layout {
                    case .carousel:
                        BPCarousel(games: games, selected: place, launching: launching, area: area, letter: letterBadge, flight: flight,
                                   tap: tapped(game:), step: { select(selected + $0) })
                    case .wheel, .wheelLeft:
                        BPWheel(games: games, selected: place, area: area, onLeft: big.layout == .wheelLeft, letter: letterBadge, flight: flight,
                                tap: tapped(game:), step: { select(selected + $0) })
                    case .row:
                        BPRow(games: games, selected: place, area: area, letter: letterBadge, flight: flight,
                              tap: tapped(game:), step: { select(selected + $0) })
                    }
                }
                .frame(width: area.width, height: area.height)
                if big.layout == .carousel {
                    BPCaption(game: games[place], width: area.width).padding(.top, 14 * dp)
                }
            }
            Spacer(minLength: 0)
        }
        .frame(width: room.width, height: room.height)
    }

    private var letterBadge: BPLetter { BPLetter(letter: letter, shown: letterShown, look: big.shown) }

    // MARK: arriving

    private func arrive() {
        big.refreshHoliday()
        if big.showLogos { logos.preload() }
        if big.discCovers { discs.preload() }
        if let last = UserDefaults.standard.string(forKey: "ui.bigPicture.lastGame"),
           let index = games.firstIndex(where: { $0.url.lastPathComponent == last }) { selected = index }
        settings.exitBigPicture = {
            endFlight()
            settings.target = nil
            big.exit()
        }
        settings.addGames = addGames
        settings.close = closeSettings
        settings.play = { game in
            endFlight()
            settings.target = nil
            if let index = games.firstIndex(of: game) { selected = index }
            launch(game)
        }
        input.pressed = pressed
        input.running = active
        playMusic()
        #if targetEnvironment(simulator)
        // The simulator has no controller: `-pressButtons "menu down a"` presses for the build's screenshots.
        let script = (UserDefaults.standard.string(forKey: "pressButtons") ?? "").split(separator: " ")
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            for name in script {
                if let button = BigPictureInput.Button.allCases.first(where: { "\($0)" == name }) { pressed(button) }
                try? await Task.sleep(nanoseconds: name == "y" ? 1_800_000_000 : 350_000_000)
            }
        }
        #endif
    }

    private func playMusic() { music.play(quiet ? nil : Look.all[big.lookIndex].key) }

    private struct Prefetch: Equatable { let place: Int; let logos, discs: Bool }

    /// Downloads the logos and discs of the games either side ahead, so moving on shows them straight away.
    private func prefetch() async {
        guard big.showLogos || big.discCovers else { return }
        try? await Task.sleep(nanoseconds: 350_000_000)   // not for every game skimmed past
        guard !Task.isCancelled else { return }
        for index in [0, 1, -1, 2, Self.jump, -Self.jump].map({ selected + $0 }) where games.indices.contains(index) {
            if big.showLogos, let url = logos.url(for: games[index]) { Task { _ = await LaunchBoxImages.shared.image(url, pixels: 1000) } }
            if big.discCovers, let url = discs.url(for: games[index]) { Task { _ = await LaunchBoxImages.shared.image(url, pixels: 600) } }
        }
    }

    // MARK: controls

    private func tapped(_ button: BigPictureInput.Button) { pressed(button) }

    private func tapped(game index: Int) {
        if index == selected { launch(games[index]) } else { select(index) }
    }

    private func pressed(_ button: BigPictureInput.Button) {
        if settings.target != nil {
            // The Siri Remote's Back leaves a page before it leaves the settings.
            settings.pressed(button == .menu && !input.padConnected && settings.page != .menu ? .b : button)
            return
        }
        guard launching == nil, flight.game == nil else { return }
        let wheel = big.layout.isWheel
        switch button {
        // The carousel and the row step with Left / Right and jump with Up / Down; the wheel, which runs up and down,
        // the other way round.
        case .left: select(selected - (wheel ? Self.jump : 1))
        case .right: select(selected + (wheel ? Self.jump : 1))
        case .up: select(selected - (wheel ? 1 : Self.jump))
        case .down: select(selected + (wheel ? 1 : Self.jump))
        case .a: if games.indices.contains(selected) { launch(games[selected]) }
        case .b: break   // Big Picture is left from its settings, never by accident
        case .y: if games.indices.contains(selected) { openSettings(for: games[selected]) }
        case .x: MenuSounds.shared.play(.submenu); big.nextLayout()
        case .menu: openSettings(for: nil)
        case .l1: MenuSounds.shared.play(.nav); big.cycleLook(-1)
        case .r1: MenuSounds.shared.play(.nav); big.cycleLook(1)
        case .l2: jumpLetter(-1)
        case .r2: jumpLetter(1)
        }
    }

    private func select(_ index: Int) {
        guard !games.isEmpty, launching == nil else { return }
        let target = min(max(index, 0), games.count - 1)
        guard target != selected else { return }
        selected = target
        UserDefaults.standard.set(games[target].url.lastPathComponent, forKey: "ui.bigPicture.lastGame")
        MenuSounds.shared.play(.nav)
    }

    private func launch(_ game: Game) {
        guard launching == nil else { return }
        MenuSounds.shared.play(.select)
        launching = game
        withAnimation(big.ease(480)) { dark = true }
        // Long enough to see the disc spin up and the screen dim, short enough not to feel slow.
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 520_000_000)
            play(game)
            try? await Task.sleep(nanoseconds: 400_000_000)
            launching = nil
            withAnimation(big.ease(480)) { dark = false }
        }
    }

    /// To the first game of the next letter (1) or the previous one (-1), going round at the ends.
    private func jumpLetter(_ step: Int) {
        guard launching == nil, games.indices.contains(selected) else { return }
        let letters = Array(Set(games.map(\.indexLetter))).sorted()
        guard let here = letters.firstIndex(of: games[selected].indexLetter) else { return }
        let next = letters[(here + step + letters.count) % letters.count]
        // The first game with that letter in the list's own order.
        if let target = games.firstIndex(where: { $0.indexLetter == next }) { select(target) }
        letter = next
        withAnimation(big.ease(160)) { letterShown = true }
        letterTimer?.cancel()
        letterTimer = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 750_000_000)
            if !Task.isCancelled { withAnimation(big.ease(260)) { letterShown = false } }
        }
    }

    // MARK: settings, and the cover that flies there and back

    /// A game's settings pull out like a drawer once its cover has landed; the main settings fade in.
    private func drawer(for target: BPSettings.Target) -> Bool {
        guard case .game = target else { return false }
        return big.coverFlight && big.screenTransitions
    }

    private func openSettings(for game: Game?) {
        MenuSounds.shared.play(.submenu)
        let highlight = input.padConnected || Platform.isTV
        guard let game else {
            settings.prepare(.main, highlight: highlight)
            withAnimation(big.screenTransitions ? big.ease(220) : nil) { settings.target = .main }
            return
        }
        settings.prepare(.game(game), highlight: highlight)
        guard big.coverFlight else {
            withAnimation(big.screenTransitions ? big.ease(220) : nil) { settings.target = .game(game) }
            return
        }
        flight.game = game
        flight.progress = 0
        travel?.cancel()
        travel = Task { @MainActor in
            do {
                // A frame at rest first, so the flight starts from the cover itself.
                try await Task.sleep(nanoseconds: 20_000_000)
                withAnimation(big.ease(260)) { flight.progress = 1 }
                try await big.wait(260)
                withAnimation(big.ease(480)) { flight.progress = 2 }
                try await big.wait(480)
                withAnimation(big.screenTransitions ? big.ease(420) : nil) { settings.target = .game(game) }
            } catch {}
        }
    }

    private func closeSettings() {
        guard let target = settings.target else { return }
        let sliding = drawer(for: target)
        withAnimation(big.screenTransitions ? big.ease(sliding ? 420 : 220) : nil) { settings.target = nil }
        guard flight.game != nil else { return }
        travel?.cancel()
        travel = Task { @MainActor in
            do {
                // The drawer slides back first; then the cover flies home.
                if sliding { try await big.wait(420) }
                withAnimation(big.ease(480)) { flight.progress = 1 }
                try await big.wait(480)
                withAnimation(big.ease(260)) { flight.progress = 0 }
                try await big.wait(280)
                flight.game = nil
            } catch {}
        }
    }

    private func endFlight() {
        travel?.cancel()
        flight.game = nil
        flight.progress = 0
    }
}

// MARK: the flying cover

/// The cover that carries a game into its settings: Y lifts the highlighted cover out of its place, flies it to the
/// top-left corner of the settings, where it stays while they are open, and closing them flies it back the same way.
struct CoverFlight {
    /// The game whose cover is flying or docked.
    var game: Game?
    /// 0 in its place, 1 lifted, 2 docked in the settings page's corner.
    var progress = 0.0
    /// Where the highlighted cover is. A box, so that keeping it up to date redraws nothing.
    let place = Place()
    final class Place { var game: Game?; var frame = CGRect.zero }

    static let dock = CGRect(x: 20 * dp, y: 14 * dp, width: 52 * dp, height: 52 * dp)

    func hides(_ other: Game) -> Bool { game == other }

    func start(in size: CGSize) -> CGRect {
        if place.game == game, place.frame.width > 1 { return place.frame }
        return CGRect(x: size.width / 2 - 120 * dp, y: size.height / 2 - 120 * dp, width: 240 * dp, height: 240 * dp)
    }
}

private struct FlyingCover: View, Animatable {
    var progress: Double
    let game: Game
    let from: CGRect
    let lift: CGFloat
    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        let rect = frame
        CoverView(game: game, cornerRadius: 8 * dp)
            .shadow(color: .black.opacity(0.45), radius: CGFloat(2 - abs(progress - 1)) * 3 * dp, y: 2 * dp)
            .frame(width: rect.width, height: rect.height)
            .position(x: rect.midX, y: rect.midY)
    }

    private var frame: CGRect {
        let up = min(CGFloat(progress), 1), scale = 1 + 0.12 * up
        let raised = CGRect(x: from.midX - from.width * scale / 2, y: from.midY - from.height * scale / 2 - lift * up,
                            width: from.width * scale, height: from.height * scale)
        guard progress > 1 else { return raised }
        let t = CGFloat(progress - 1), dock = CoverFlight.dock
        return CGRect(x: raised.minX + (dock.minX - raised.minX) * t, y: raised.minY + (dock.minY - raised.minY) * t,
                      width: raised.width + (dock.width - raised.width) * t, height: raised.height + (dock.height - raised.height) * t)
    }
}
