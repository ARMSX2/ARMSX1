import SwiftUI

/// Big Picture's settings: pages with large rows that a controller can move through, in the current look's colours, as
/// Android's are. They change the same settings as the library's pages.
final class BPSettings: ObservableObject {
    enum Target: Equatable { case main, game(Game) }
    enum Page: String { case menu, themes, customisation, display, performance, controllers, hotkeys, buttons }

    @Published var target: Target?
    @Published private(set) var page = Page.menu
    /// The row or tile the controller is on; nil with touch.
    @Published private(set) var focus: String?
    @Published private var openSections: Set<String> = []
    /// The tile Y picked up to move.
    @Published private(set) var moving: Page?
    @Published private var order = BPSettings.savedOrder()
    private var openedAt = Date()
    /// Bumped by every change, so the rows show their new values.
    @Published private var changes = 0
    /// Tiles or theme cards side by side; the page tells it as it is laid out.
    var columns = 3

    var close: () -> Void = {}
    var exitBigPicture: () -> Void = {}
    var addGames: () -> Void = {}
    var play: (Game) -> Void = { _ in }
    private var lastTile = "themes"
    private var usesFocus = false

    struct Item: Identifiable {
        enum Kind {
            case tile(glyph: String, action: () -> Void)
            case look(Int)
            case action(() -> Void)
            case section(open: Bool, action: () -> Void)
            case toggle(Bool, (Bool) -> Void)
            case choice([String], Int, (Int) -> Void)
            case slider(Int, ClosedRange<Int>, step: Int, (Int) -> Void)
            case note
        }
        let id: String
        let title: String
        var detail = ""
        let kind: Kind
        var isNote: Bool { if case .note = kind { return true } else { return false } }
        var isCell: Bool {
            switch kind {
            case .tile, .look: return true
            default: return false
            }
        }
    }

    var game: Game? { if case .game(let game)? = target ?? opening { return game } else { return nil } }
    private var opening: Target?

    func prepare(_ target: Target, highlight: Bool) {
        opening = target
        usesFocus = highlight
        page = .menu
        moving = nil
        order = Self.savedOrder()
        openedAt = Date()
        openSections = []
        if case .game = target { lastTile = "play" } else { lastTile = order.first?.rawValue ?? "themes" }
        focus = highlight ? lastTile : nil
    }

    var title: String { page == .menu ? game?.title ?? "Settings" : Self.name(page) }

    // MARK: moving about

    func pressed(_ button: BigPictureInput.Button) {
        usesFocus = true
        if moving != nil { return move(tileWith: button) }
        let list = items.filter { !$0.isNote }
        guard let place = list.firstIndex(where: { $0.id == focus }) else {
            switch button {
            case .b: back()
            case .menu: startButton()
            default: focus = list.first?.id
            }
            return
        }
        let item = list[place]
        switch button {
        case .up, .down, .left, .right: move(button, in: list, from: place)
        case .a: activate(item)
        case .b: back()
        case .menu: startButton()
        case .l1: cycle(-1)
        case .r1: cycle(1)
        // Y also opens a game's settings: that press must not pick up a tile as the menu appears.
        case .y:
            guard page == .menu, let tile = Page(rawValue: item.id), Date().timeIntervalSince(openedAt) > 0.6 else { return }
            moving = tile
            MenuSounds.shared.play(.submenu)
        case .x, .l2, .r2: break
        }
    }

    // MARK: moving a tile

    private static let defaultOrder: [Page] = [.customisation, .themes, .display, .performance, .controllers, .hotkeys, .buttons]

    private static func savedOrder() -> [Page] {
        let saved = (UserDefaults.standard.stringArray(forKey: "ui.bigPicture.tileOrder") ?? []).compactMap(Page.init(rawValue:))
        return saved.filter(defaultOrder.contains) + defaultOrder.filter { !saved.contains($0) }
    }

    private func move(tileWith button: BigPictureInput.Button) {
        guard let tile = moving else { return }
        switch button {
        case .left: step(tile, -1)
        case .right: step(tile, 1)
        case .up: step(tile, -columns)
        case .down: step(tile, columns)
        case .a, .y:
            UserDefaults.standard.set(order.map(\.rawValue), forKey: "ui.bigPicture.tileOrder")
            moving = nil
            MenuSounds.shared.play(.select)
        case .b, .menu:
            order = Self.savedOrder()
            moving = nil
            MenuSounds.shared.play(.back)
        default: break
        }
    }

    private func step(_ tile: Page, _ by: Int) {
        let shown = pages
        guard let from = shown.firstIndex(of: tile) else { return }
        let to = min(max(from + by, 0), shown.count - 1)
        guard to != from, let target = order.firstIndex(of: shown[to]) else { return }
        order.removeAll { $0 == tile }
        order.insert(tile, at: target)
        MenuSounds.shared.play(.nav)
    }

    /// What the menu says above its tiles.
    var menuHint: String {
        if let moving { return "Moving \(Self.name(moving)): D-pad to move · A to place · B to cancel" }
        return game != nil ? "START to play · Y on a tile to move it" : "Press Y on a tile to move it."
    }

    private static func name(_ page: Page) -> String {
        switch page {
        case .menu: return "Settings"
        case .themes: return "Themes"
        case .customisation: return "Customisation"
        case .display: return "Display"
        case .performance: return "Performance"
        case .controllers: return "Controllers"
        case .hotkeys: return "Hotkeys"
        case .buttons: return "Controller buttons"
        }
    }

    /// The icons of Android's settings tiles.
    private static func glyph(_ page: Page) -> String {
        switch page {
        case .menu: return ""
        case .themes: return "✿"
        case .customisation: return "◈"
        case .display: return "◫"
        case .performance: return "↯"
        case .controllers: return "⌁"
        case .hotkeys: return "⌘"
        case .buttons: return "⊕"
        }
    }

    /// Start on a game's settings plays that game; on the main settings it goes back to the games.
    private func startButton() {
        if let game { play(game) } else { MenuSounds.shared.play(.back); close() }
    }

    func back() {
        MenuSounds.shared.play(.back)
        if page == .menu { close() } else { show(.menu) }
    }

    private func move(_ button: BigPictureInput.Button, in list: [Item], from place: Int) {
        let item = list[place]
        var target = place
        if item.isCell {
            // A grid of tiles or cards, possibly with rows above it.
            let first = list.firstIndex(where: \.isCell) ?? 0, last = list.lastIndex(where: \.isCell) ?? place
            switch button {
            case .left: target = max(first, place - 1)
            case .right: target = min(last, place + 1)
            case .up: target = place - columns >= first ? place - columns : max(0, first - 1)
            default:
                if place + columns <= last { target = place + columns }
                else if (last - first) / columns > (place - first) / columns { target = last }
                else { target = min(list.count - 1, last + 1) }
                if target > last && last == list.count - 1 { target = place }
            }
            if button == .up && first == 0 && place - columns < 0 { target = place }
        } else {
            switch button {
            case .up: target = max(0, place - 1)
            case .down: target = min(list.count - 1, place + 1)
            case .left: adjust(item, -1); return
            default: adjust(item, 1); return
            }
        }
        guard target != place else { return }
        MenuSounds.shared.play(.nav)
        focus = list[target].id
    }

    /// Left and Right on a row change its value.
    func adjust(_ item: Item, _ step: Int) {
        switch item.kind {
        case .toggle(let on, let set): if on != (step > 0) { set(step > 0); played(step > 0) }
        case .choice(let names, let index, let set):
            let next = index + step
            guard names.indices.contains(next) else { return }
            set(next)
            MenuSounds.shared.play(.nav)
        case .slider(let value, let range, let size, let set):
            let next = min(max(value + step * size, range.lowerBound), range.upperBound)
            guard next != value else { return }
            set(next)
            MenuSounds.shared.play(.nav)
        default: return
        }
        changes += 1
    }

    func activate(_ item: Item) {
        switch item.kind {
        case .tile(_, let action), .action(let action), .section(_, let action): MenuSounds.shared.play(.submenu); action()
        case .look(let index): MenuSounds.shared.play(.nav); BigPicture.shared.selectLook(index)
        case .toggle(let on, let set): set(!on); played(!on)
        case .choice(let names, let index, let set): set((index + 1) % max(1, names.count)); MenuSounds.shared.play(.nav)
        case .slider, .note: return
        }
        changes += 1
    }

    /// A value picked by touch.
    func pick(_ set: (Int) -> Void, _ value: Int) {
        set(value)
        MenuSounds.shared.play(.nav)
        changes += 1
    }

    private func played(_ on: Bool) { MenuSounds.shared.play(on ? .toggleOn : .toggleOff) }

    private func show(_ page: Page) {
        if self.page == .menu, page != .menu { lastTile = page.rawValue }
        self.page = page
        focus = nil
        guard usesFocus else { return }
        focus = page == .menu ? lastTile : items.first { !$0.isNote }?.id
    }

    /// L1 / R1 flick between the pages.
    private func cycle(_ step: Int) {
        guard page != .menu, let place = pages.firstIndex(of: page) else { return }
        MenuSounds.shared.play(.nav)
        show(pages[(place + step + pages.count) % pages.count])
        lastTile = page.rawValue
    }

    // MARK: what is on each page

    private var pages: [Page] {
        game == nil ? order : order.filter { [.display, .performance, .controllers].contains($0) }
    }

    var items: [Item] {
        switch page {
        case .menu: return menu
        case .themes: return themes
        case .customisation: return customisation
        case .display: return game.map(gameDisplay) ?? display
        case .performance: return game.map(gamePerformance) ?? performance
        case .controllers: return game.map(gameControllers) ?? controllers
        case .hotkeys: return hotkeys
        case .buttons: return buttons
        }
    }

    private func tile(_ page: Page) -> Item {
        Item(id: page.rawValue, title: Self.name(page), kind: .tile(glyph: Self.glyph(page)) { [weak self] in self?.show(page) })
    }

    private var menu: [Item] {
        let exit = Item(id: "exit", title: "Exit Big Picture", kind: .tile(glyph: "⏏\u{FE0E}") { [weak self] in self?.exitBigPicture() })
        if let game {
            var tiles = [Item(id: "play", title: "Play", kind: .tile(glyph: "▶\u{FE0E}") { [weak self] in self?.play(game) })] + pages.map(tile)
            if stored(game) != nil {
                tiles.append(Item(id: "reset", title: "Use global settings", kind: .tile(glyph: "↺") { [weak self] in
                    UserDefaults.standard.removeObject(forKey: Self.key(game))
                    self?.focus = self?.usesFocus == true ? "play" : nil
                }))
            }
            return tiles + [exit]
        }
        return pages.map(tile) + [
                Item(id: "add", title: "Add games", kind: .tile(glyph: "＋") { [weak self] in self?.addGames() }), exit]
    }

    private var themes: [Item] {
        let music = BigPictureMusic.shared, sounds = MenuSounds.shared
        var list = [
            Item(id: "themes.about", title: "The look of Big Picture: its colours, background and music. In Big Picture, L and R also step through them.", kind: .note),
            toggle("music", "Big Picture music", music.enabled, "Each Big Picture look has its own music, made on the device.") { music.enabled = $0 },
        ]
        if music.enabled { list.append(slider("volume", "Big Picture music volume", music.volume, 0...100, 5) { music.volume = $0 }) }
        list.append(toggle("sounds", "Menu sounds", sounds.enabled) { sounds.enabled = $0 })
        if sounds.enabled { list.append(slider("soundVolume", "Menu sound volume", sounds.volume, 0...100, 5) { sounds.volume = $0 }) }
        // The looks in a drop-down, closed to begin with.
        list.append(section("looks", "Big Picture looks"))
        if openSections.contains("looks") {
            list += Look.all.indices.map { Item(id: "look.\(Look.all[$0].key)", title: Look.all[$0].name, kind: .look($0)) }
        }
        return list
    }

    private var customisation: [Item] {
        let big = BigPicture.shared
        var list = [toggle("startIn", "Start in Big Picture", big.startIn,
                           "Open the app on Big Picture, the full-screen controller library, instead of the normal library.") { big.startIn = $0 },
                    section("animations", "Animations")]
        if openSections.contains("animations") {
            list += [
                toggle("motion", "Big Picture background motion", big.backgroundMotion, "The moving backgrounds in Big Picture: snow, fireworks, bats, lanterns and the rest. Off leaves the picture still.") { big.backgroundMotion = $0 },
                toggle("effects", "Big Picture cover effects", big.coverEffects, "The disc that slides out and spins, and the tilted cases either side.") { big.coverEffects = $0 },
                toggle("flight", "Game settings cover animation", big.coverFlight, "In Big Picture, Y lifts the game's cover up and flies it to the corner of its settings, where it stays until you close them; then it flies back.") { big.coverFlight = $0 },
                toggle("spin", "Spin the selected disc", big.spinDiscs) { big.spinDiscs = $0 },
                toggle("transitions", "Screen transitions", big.screenTransitions, "The fade and zoom when moving between screens. Off switches screens instantly.") { big.screenTransitions = $0 },
                slider("speed", "Animation speed", big.speedPercent, 50...200, 10, "How fast Big Picture's animations play. Higher is faster; 100% is normal.") { big.speedPercent = $0 },
            ]
        }
        list.append(section("holidays", "Holiday looks"))
        if openSections.contains("holidays") {
            list.append(toggle("holidayLooks", "Holiday looks on their dates", big.holidayLooks, "Big Picture switches to the holiday's look on its dates (New Year, Lunar New Year, Valentine's, St Patrick's, Easter, Halloween, Harvest, Diwali, and Christmas through December), then back to your own look. A look you pick yourself wins for the rest of that holiday.") { big.setHolidayLooks($0) })
            if big.holidayLooks {
                let today = big.holidayToday.map { "Today: " + Look.all[Look.index(of: $0)].name }
                list.append(Item(id: "today", title: today ?? "No holiday today: your own look is showing.", kind: .note))
            }
        }
        list.append(section("screen", "Big Picture screen"))
        if openSections.contains("screen") {
            let layouts = BigPicture.Layout.allCases
            list += [
                choice("view", "View", layouts.map(\.name), layouts.firstIndex(of: big.layout) ?? 0) { big.layout = layouts[$0] },
                toggle("hints", "Button hints", big.showHints, "The row of buttons and what they do along the bottom of Big Picture. Off hides it, and the game covers take the room. It always shows with no controller connected.") { big.showHints = $0 },
                toggle("logos", "Game logos", big.showLogos, "Each game's logo in place of its name in Big Picture, for the games that have one. Logos are downloaded as games are shown (from the LaunchBox games database) and kept for next time.") { big.showLogos = $0 },
                choice("covers", "Covers", ["Box", "Disc"], big.discCovers ? 1 : 0) { big.discCovers = $0 == 1 },
                choice("coverSize", "Box art size", BigPicture.sizes.map { "\($0)%" }, BigPicture.sizes.firstIndex(of: big.coverSize) ?? 2) { big.coverSize = BigPicture.sizes[$0] },
                choice("logoSize", "Logo size", BigPicture.sizes.map { "\($0)%" }, BigPicture.sizes.firstIndex(of: big.logoSize) ?? 2) { big.logoSize = BigPicture.sizes[$0] },
            ]
        }
        return list
    }

    // The app's own settings, by the names the library's pages keep them under.

    private static let store = UserDefaults.standard
    private static func flag(_ key: String, _ standard: Bool = false) -> Bool { store.object(forKey: key) == nil ? standard : store.bool(forKey: key) }
    private static func number(_ key: String, _ standard: Int = 0) -> Int { store.object(forKey: key) == nil ? standard : store.integer(forKey: key) }

    private static let aspects = ["4:3", "16:9", "Stretch"], aspectNames = ["Original 4:3", "16:9", "Stretch"]
    private static let multipliers = [2, 3, 4, 0], multiplierNames = ["2×", "3×", "4×", "Max"]
    private static let clocks = [100, 125, 150, 200, 300, 400]
    private static let taps = ["Off", "Port 1", "Port 2", "Both"]
    private static let clockHelp = "Helps games that slow down in busy scenes keep their frame rate. Higher values make the device work harder and use more battery, and a few games glitch: go back to 100% if one does."
    private static let generationHelp = "Adds in-between pictures when a game runs at 30 or 20 fps, and on 120 Hz screens. Motion looks smoother, with up to one game frame more delay."

    private var display: [Item] {
        let store = Self.store
        var list = [
            toggle("smooth", "Smooth picture", Self.flag("smoothPicture")) { store.set($0, forKey: "smoothPicture") },
            toggle("integer", "Integer scaling", Self.flag("integerScaling")) { store.set($0, forKey: "integerScaling") },
            choice("aspect", "Aspect ratio", Self.aspectNames, Self.aspects.firstIndex(of: store.string(forKey: "pictureAspect") ?? "4:3") ?? 0) { store.set(Self.aspects[$0], forKey: "pictureAspect") },
        ]
        #if os(iOS)
        list.append(toggle("touch", "Touch controls", Self.flag("showTouchControls", true)) { store.set($0, forKey: "showTouchControls") })
        let opacity = store.object(forKey: "touchControlOpacity") == nil ? 0.75 : store.double(forKey: "touchControlOpacity")
        list.append(slider("opacity", "Touch control opacity", Int((opacity * 100).rounded()), 0...100, 5) { store.set(Double($0) / 100, forKey: "touchControlOpacity") })
        #endif
        return list
    }

    private var performance: [Item] {
        let store = Self.store
        var list = [toggle("generation", "Frame generation", Self.flag("frameGeneration"), Self.generationHelp) { store.set($0, forKey: "frameGeneration") }]
        if Self.flag("frameGeneration") {
            list.append(choice("multiplier", "Frame generation multiplier", Self.multiplierNames,
                               Self.multipliers.firstIndex(of: Self.number("frameGenerationMultiplier")) ?? 3) { store.set(Self.multipliers[$0], forKey: "frameGenerationMultiplier") })
        }
        list.append(choice("clock", "CPU overclock", Self.clocks.map { "\($0)%" }, Self.clocks.firstIndex(of: Self.number("cpuOverclock", 100)) ?? 0, Self.clockHelp) { store.set(Self.clocks[$0], forKey: "cpuOverclock") })
        let input = InputSettings.shared, speeds = [2, 3, 4, 0]
        list.append(choice("fastForward", "Fast-forward speed", ["2×", "3×", "4×", "Fastest"], speeds.firstIndex(of: input.config.fastForwardSpeed) ?? 1) { input.config.fastForwardSpeed = speeds[$0] })
        return list
    }

    private var controllers: [Item] {
        let store = Self.store, input = InputSettings.shared, devices = PortDevice.available
        var list = [toggle("analog", "Analog sticks", Self.flag("analogController")) { store.set($0, forKey: "analogController") }]
        for port in 1...2 {
            list.append(choice("port\(port)", "Port \(port)", devices.map(\.label), devices.firstIndex { $0.rawValue == Self.number("port\(port)Device") } ?? 0) {
                store.set(devices[$0].rawValue, forKey: "port\(port)Device")
            })
        }
        list.append(choice("multitap", "Multitap", Self.taps, Self.number("multitapMask"), "For games that support it: up to 5 players on one port, 8 on both.") { store.set($0, forKey: "multitapMask") })
        list.append(toggle("vibration", "Controller vibration", input.config.vibration) { input.config.vibration = $0 })
        #if os(iOS)
        list.append(toggle("phone", "iPhone vibration with touch controls", input.config.phoneVibration) { input.config.phoneVibration = $0 })
        #endif
        return list
    }

    private var hotkeys: [Item] {
        let input = InputSettings.shared, all = PadButton.allCases
        var list = [
            Item(id: "hotkeys.about", title: "Hold the hotkey button and press the action's button.", kind: .note),
            choice("modifier", "Hotkey button", all.map(\.label), all.firstIndex(of: input.config.hotkeyModifier) ?? 0) { input.config.hotkeyModifier = all[$0] },
        ]
        for action in HotkeyAction.allCases where action != .pauseMenu {
            let options = [PadButton?.none] + all.filter { $0 != input.config.hotkeyModifier }.map { Optional($0) }
            list.append(choice("hotkey." + action.rawValue, action.label, options.map { $0.map { "+ " + $0.label } ?? "None" },
                               options.firstIndex(of: input.config.padHotkeys[action]) ?? 0) { input.config.padHotkeys[action] = options[$0] })
        }
        list.append(toggle("home", "Home button opens the pause menu", input.config.pauseOnHome) { input.config.pauseOnHome = $0 })
        list.append(toggle("sticks", "L3 + R3 open the pause menu", input.config.pauseOnStickClicks) { input.config.pauseOnStickClicks = $0 })
        return list
    }

    private var buttons: [Item] {
        let input = InputSettings.shared, options = [PadButton?.none] + PadButton.allCases.map { Optional($0) }
        return PSXControl.allCases.map { control in
            choice("button." + control.rawValue, control.label, options.map { $0?.label ?? "None" }, options.firstIndex(of: input.config.pad[control]) ?? 0) {
                input.config.pad[control] = options[$0]
            }
        } + [Item(id: "resetButtons", title: "Reset controls to defaults", kind: .action { input.reset() })]
    }

    // MARK: a game's own settings, in the same store as the pause menu's

    private static func key(_ game: Game) -> String { "gameSettings." + game.url.lastPathComponent.lowercased() }

    private func stored(_ game: Game) -> GameOverrides? {
        Self.store.data(forKey: Self.key(game)).flatMap { try? JSONDecoder().decode(GameOverrides.self, from: $0) }
    }

    private func profile(_ game: Game) -> GameOverrides {
        if let own = stored(game) { return own }
        let store = Self.store
        return GameOverrides(smooth: Self.flag("smoothPicture"), integerScaling: Self.flag("integerScaling"),
                             aspect: store.string(forKey: "pictureAspect") ?? "4:3", touch: Self.flag("showTouchControls", true),
                             opacity: store.object(forKey: "touchControlOpacity") == nil ? 0.75 : store.double(forKey: "touchControlOpacity"),
                             analog: Self.flag("analogController"), multitap: Self.number("multitapMask"),
                             frameGeneration: Self.flag("frameGeneration"), frameGenerationMultiplier: Self.number("frameGenerationMultiplier"),
                             cpuOverclock: Self.number("cpuOverclock", 100), port1Device: Self.number("port1Device"), port2Device: Self.number("port2Device"))
    }

    private func change(_ game: Game, _ edit: (inout GameOverrides) -> Void) {
        var own = profile(game)
        edit(&own)
        if let data = try? JSONEncoder().encode(own) { Self.store.set(data, forKey: Self.key(game)) }
    }

    private func gameDisplay(_ game: Game) -> [Item] {
        let own = profile(game)
        var list = [
            toggle("smooth", "Smooth picture", own.smooth) { on in self.change(game) { $0.smooth = on } },
            toggle("integer", "Integer scaling", own.integerScaling) { on in self.change(game) { $0.integerScaling = on } },
            choice("aspect", "Aspect ratio", Self.aspectNames, Self.aspects.firstIndex(of: own.aspect) ?? 0) { index in self.change(game) { $0.aspect = Self.aspects[index] } },
        ]
        #if os(iOS)
        list.append(toggle("touch", "Touch controls", own.touch) { on in self.change(game) { $0.touch = on } })
        list.append(slider("opacity", "Touch control opacity", Int((own.opacity * 100).rounded()), 0...100, 5) { value in self.change(game) { $0.opacity = Double(value) / 100 } })
        #endif
        return list
    }

    private func gamePerformance(_ game: Game) -> [Item] {
        let own = profile(game)
        let generation = own.frameGeneration ?? Self.flag("frameGeneration")
        var list = [toggle("generation", "Frame generation", generation, Self.generationHelp) { on in self.change(game) { $0.frameGeneration = on } }]
        if generation {
            let multiplier = own.frameGenerationMultiplier ?? Self.number("frameGenerationMultiplier")
            list.append(choice("multiplier", "Frame generation multiplier", Self.multiplierNames, Self.multipliers.firstIndex(of: multiplier) ?? 3) { index in
                self.change(game) { $0.frameGenerationMultiplier = Self.multipliers[index] }
            })
        }
        let clock = own.cpuOverclock ?? Self.number("cpuOverclock", 100)
        list.append(choice("clock", "CPU overclock", Self.clocks.map { "\($0)%" }, Self.clocks.firstIndex(of: clock) ?? 0, Self.clockHelp) { index in
            self.change(game) { $0.cpuOverclock = Self.clocks[index] }
        })
        return list
    }

    private func gameControllers(_ game: Game) -> [Item] {
        let own = profile(game), devices = PortDevice.available
        let first = own.port1Device ?? Self.number("port1Device"), second = own.port2Device ?? Self.number("port2Device")
        return [
            toggle("analog", "Analog sticks", own.analog) { on in self.change(game) { $0.analog = on } },
            choice("port1", "Port 1", devices.map(\.label), devices.firstIndex { $0.rawValue == first } ?? 0) { index in self.change(game) { $0.port1Device = devices[index].rawValue } },
            choice("port2", "Port 2", devices.map(\.label), devices.firstIndex { $0.rawValue == second } ?? 0) { index in self.change(game) { $0.port2Device = devices[index].rawValue } },
            choice("multitap", "Multitap", Self.taps, own.multitap) { index in self.change(game) { $0.multitap = index } },
        ]
    }

    // MARK: rows

    private func section(_ id: String, _ title: String) -> Item {
        Item(id: "section." + id, title: title, kind: .section(open: openSections.contains(id)) { [weak self] in
            guard let self else { return }
            if self.openSections.remove(id) == nil { self.openSections.insert(id) }
        })
    }
    private func toggle(_ id: String, _ title: String, _ value: Bool, _ detail: String = "", _ set: @escaping (Bool) -> Void) -> Item {
        Item(id: id, title: title, detail: detail, kind: .toggle(value, set))
    }
    private func choice(_ id: String, _ title: String, _ names: [String], _ index: Int, _ detail: String = "", _ set: @escaping (Int) -> Void) -> Item {
        Item(id: id, title: title, detail: detail, kind: .choice(names, min(max(index, 0), max(0, names.count - 1)), set))
    }
    private func slider(_ id: String, _ title: String, _ value: Int, _ range: ClosedRange<Int>, _ step: Int, _ detail: String = "", _ set: @escaping (Int) -> Void) -> Item {
        Item(id: id, title: title, detail: detail, kind: .slider(value, range, step: step, set))
    }
}

/// The look's colours for the settings, as Android's BigPictureTheme makes them: its glow as the accent, its ink as text,
/// and translucent panels, so the moving background shows through. Light looks get light panels.
private struct BPTheme {
    let look: Look
    let primary, onPrimary, chosen, surface, track: BPColor
    init(_ look: Look) {
        self.look = look
        if look.ink.luminance < 0.5 {
            primary = look.glow.mix(look.ink, 0.25)
            onPrimary = BPColor(0xFFFF_FFFF)
            chosen = look.panelLight.mix(look.glow, 0.3)
            surface = look.panelLight.with(alpha: 0.86)
            track = look.panelLight.mix(look.panelDark, 0.25).with(alpha: 0.9)
        } else {
            let panel = look.skyTop.mix(look.skyMid, 0.35)
            primary = look.glow
            onPrimary = look.panelInk
            chosen = look.skyMid.mix(look.glow, 0.35)
            surface = panel.with(alpha: 0.84)
            track = panel.mix(look.skyLow, 0.35).with(alpha: 0.9)
        }
    }
    var ink: Color { look.ink.color }
    var soft: Color { look.inkSoft.color }
    var outline: Color { look.inkSoft.opacity(0.55) }
}

struct BPSettingsView: View {
    @ObservedObject var settings: BPSettings
    let touch: Bool
    let dockedCover: Bool
    @ViewBuilder let backdrop: () -> BigPictureBackdrop
    @ObservedObject private var big = BigPicture.shared

    var body: some View {
        let theme = BPTheme(big.shown)
        VStack(spacing: 0) {
            bar(theme)
            GeometryReader { room in
                ScrollViewReader { scroller in
                    ScrollView(showsIndicators: false) {
                        content(theme, width: room.size.width - 40 * dp)
                            .padding(.horizontal, 20 * dp)
                            .padding(.vertical, 12 * dp)
                    }
                    .id(settings.page)   // each page starts at its top
                    .onChange(of: settings.focus) { focus in
                        guard let focus else { return }
                        withAnimation(big.ease(180)) { scroller.scrollTo(focus, anchor: .center) }
                    }
                }
            }
        }
        .background(backdrop().ignoresSafeArea())
    }

    private func bar(_ theme: BPTheme) -> some View {
        HStack(spacing: 14 * dp) {
            if dockedCover { Color.clear.frame(width: 52 * dp, height: 52 * dp) }   // the flown-in cover lands here
            if touch {
                Text("←").font(.system(size: 24 * dp, weight: .bold)).foregroundColor(theme.ink)
                    .frame(width: 48 * dp, height: 48 * dp)
                    .touchTap { settings.back() }
                    .accessibilityLabel("Back")
                    .accessibilityAddTraits(.isButton)
            }
            Text(settings.title)
                .font(.system(size: 26 * dp, weight: .heavy)).tracking(1.5 * dp)
                .foregroundColor(theme.ink).textDrop(theme.look)
                .lineLimit(1).minimumScaleFactor(0.6)
            Spacer()
            if !touch {
                Text(settings.game != nil ? "START  Play     B  Back" : "B  Back")
                    .font(.system(size: 13 * dp, weight: .bold)).foregroundColor(theme.soft).textDrop(theme.look).lineLimit(1)
            }
        }
        .padding(.horizontal, 20 * dp)
        .padding(.top, 14 * dp)
        .frame(height: 74 * dp, alignment: .top)
    }

    @ViewBuilder private func content(_ theme: BPTheme, width: CGFloat) -> some View {
        let items = settings.items
        let cells = items.filter(\.isCell), first = items.firstIndex(where: \.isCell) ?? items.count
        let looks = settings.page != .menu
        let columns = looks ? min(max(Int(width / (190 * dp)), 2), 6) : min(max(Int(width / (230 * dp)), 2), 5)
        VStack(spacing: 10 * dp) {
            if settings.page == .menu, !touch {
                Text(settings.menuHint).font(.system(size: 14 * dp, weight: .medium))
                    .foregroundColor(settings.moving != nil ? Self.gold : theme.soft).textDrop(theme.look)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.leading, 4 * dp)
            }
            ForEach(items[..<first]) { row($0, theme) }
            if !cells.isEmpty {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12 * dp), count: columns), spacing: 12 * dp) {
                    ForEach(cells) { item in
                        if case .look(let index) = item.kind { lookCard(item, index, theme) } else { tile(item, theme) }
                    }
                }
                .onAppear { settings.columns = columns }
                .onChange(of: columns) { settings.columns = $0 }
            }
        }
    }

    private static let gold = BPColor(0xFFFF_C93C).color

    private func tile(_ item: BPSettings.Item, _ theme: BPTheme) -> some View {
        let lit = settings.focus == item.id, lifted = settings.moving?.rawValue == item.id
        var glyph = ""
        if case .tile(let symbol, _) = item.kind { glyph = symbol }
        return VStack(spacing: 8 * dp) {
            Text(glyph).font(.system(size: 38 * dp)).foregroundColor(theme.primary.color)
            Text(item.title).font(.system(size: 16 * dp, weight: .heavy)).tracking(1.5 * dp).foregroundColor(theme.ink)
                .textDrop(theme.look).lineLimit(1).minimumScaleFactor(0.6)
        }
        .padding(14 * dp)
        .frame(maxWidth: .infinity)
        .frame(height: 128 * dp)
        .panel(theme, lit: lit, radius: 18)
        .overlay(RoundedRectangle(cornerRadius: 18 * dp).strokeBorder(Self.gold, lineWidth: lifted ? 3 * dp : 0))
        .scaleEffect(lifted ? 1.05 : 1)
        .touchTap { settings.activate(item) }
        .accessibilityElement(children: .ignore).accessibilityLabel(item.title).accessibilityAddTraits(.isButton)
        .id(item.id)
    }

    private func lookCard(_ item: BPSettings.Item, _ index: Int, _ theme: BPTheme) -> some View {
        let chosen = index == big.lookIndex
        let lit = settings.focus == nil ? chosen : settings.focus == item.id
        let shape = RoundedRectangle(cornerRadius: 16 * dp)
        return VStack(spacing: 8 * dp) {
            LookPicture(look: Look.all[index])
                .frame(height: 110 * dp)
                .clipShape(RoundedRectangle(cornerRadius: 10 * dp))
                .overlay(alignment: .topTrailing) {
                    if chosen {
                        Text("✓").font(.system(size: 16 * dp, weight: .black)).foregroundColor(Look.all[index].ink.color).padding(6 * dp)
                    }
                }
            Text(item.title).font(.system(size: 14 * dp, weight: .semibold)).foregroundColor(theme.ink).textDrop(theme.look).lineLimit(1)
        }
        .padding(10 * dp)
        .background(shape.fill(lit ? theme.chosen.color : theme.surface.color))
        .overlay(shape.strokeBorder(chosen ? theme.primary.color : theme.outline, lineWidth: (chosen ? 3 : 1) * dp))
        .overlay(shape.strokeBorder(theme.ink, lineWidth: settings.focus == item.id ? 2 * dp : 0))
        .touchTap { settings.activate(item) }
        .accessibilityElement(children: .ignore).accessibilityLabel(item.title).accessibilityAddTraits(.isButton)
        .id(item.id)
    }

    @ViewBuilder private func row(_ item: BPSettings.Item, _ theme: BPTheme) -> some View {
        if item.isNote {
            Text(item.title).font(.system(size: 14 * dp, weight: .semibold)).foregroundColor(theme.soft).textDrop(theme.look)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 4 * dp)
        } else {
            VStack(alignment: .leading, spacing: 8 * dp) {
                HStack(spacing: 12 * dp) {
                    Text(item.title).font(.system(size: 16 * dp, weight: .semibold)).tracking(0.5 * dp).foregroundColor(theme.ink)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    trailing(item, theme)
                }
                if !item.detail.isEmpty {
                    Text(item.detail).font(.system(size: 13 * dp, weight: .medium)).foregroundColor(theme.soft)
                        .fixedSize(horizontal: false, vertical: true)
                }
                below(item, theme)
            }
            .padding(14 * dp)
            .panel(theme, lit: settings.focus == item.id, radius: 16)
            .touchTap { if tappable(item) { settings.activate(item) } }
            .accessibilityElement(children: .combine)
            .id(item.id)
        }
    }

    private func tappable(_ item: BPSettings.Item) -> Bool {
        switch item.kind {
        case .toggle, .action, .section: return true
        default: return false
        }
    }

    /// Few short choices sit side by side; long lists step with arrows.
    private func sideBySide(_ names: [String]) -> Bool { names.count <= 6 && names.reduce(0) { $0 + $1.count } <= 34 }

    @ViewBuilder private func trailing(_ item: BPSettings.Item, _ theme: BPTheme) -> some View {
        switch item.kind {
        case .toggle(let on, _):
            Capsule().fill(on ? theme.primary.color : theme.track.color)
                .frame(width: 50 * dp, height: 28 * dp)
                .overlay(Capsule().strokeBorder(theme.outline, lineWidth: dp))
                .overlay(alignment: on ? .trailing : .leading) {
                    Circle().fill(on ? theme.onPrimary.color : theme.soft).padding(4 * dp)
                }
                .animation(big.ease(150), value: on)
        case .section(let open, _):
            Text(open ? "▾" : "▸").font(.system(size: 20 * dp, weight: .bold)).foregroundColor(theme.primary.color)
        case .slider(let value, _, _, _):
            Text("\(value)%").font(.system(size: 15 * dp, weight: .bold)).monospacedDigit().foregroundColor(theme.primary.color)
        case .choice(let names, let index, _) where !sideBySide(names):
            HStack(spacing: 4 * dp) {
                arrow("◀", index > 0, theme) { settings.adjust(item, -1) }
                Text(names[index]).font(.system(size: 15 * dp, weight: .bold)).foregroundColor(theme.primary.color)
                    .lineLimit(1).minimumScaleFactor(0.7).frame(minWidth: 110 * dp)
                arrow("▶", index < names.count - 1, theme) { settings.adjust(item, 1) }
            }
        default: EmptyView()
        }
    }

    private func arrow(_ text: String, _ on: Bool, _ theme: BPTheme, _ action: @escaping () -> Void) -> some View {
        Text(text).font(.system(size: 15 * dp, weight: .bold)).foregroundColor(theme.ink).opacity(on ? 1 : 0.25)
            .frame(width: 40 * dp, height: 32 * dp)
            .touchTap(action)
    }

    @ViewBuilder private func below(_ item: BPSettings.Item, _ theme: BPTheme) -> some View {
        switch item.kind {
        case .choice(let names, let index, let set) where sideBySide(names):
            HStack(spacing: 6 * dp) {
                ForEach(names.indices, id: \.self) { place in
                    Text(names[place])
                        .font(.system(size: 14 * dp, weight: .bold))
                        .foregroundColor(place == index ? theme.onPrimary.color : theme.ink)
                        .lineLimit(1).minimumScaleFactor(0.6)
                        .frame(maxWidth: .infinity)
                        .frame(height: 34 * dp)
                        .background(RoundedRectangle(cornerRadius: 10 * dp).fill(place == index ? theme.primary.color : theme.track.color))
                        .touchTap { settings.pick(set, place) }
                }
            }
        case .slider(let value, let range, let step, let set):
            BPSlider(value: value, range: range, step: step, track: theme.track.color, fill: theme.primary.color) { settings.pick(set, $0) }
        default: EmptyView()
        }
    }
}

/// A bar to drag (SwiftUI's Slider does not exist on tvOS); a controller moves it with Left and Right.
private struct BPSlider: View {
    let value: Int
    let range: ClosedRange<Int>
    let step: Int
    let track: Color
    let fill: Color
    let set: (Int) -> Void

    var body: some View {
        GeometryReader { room in
            let part = CGFloat(value - range.lowerBound) / CGFloat(range.upperBound - range.lowerBound), knob = 22 * dp
            ZStack(alignment: .leading) {
                Capsule().fill(track).frame(height: 8 * dp)
                Capsule().fill(fill).frame(width: knob + (room.size.width - knob) * part, height: 8 * dp)
                Circle().fill(fill).frame(width: knob, height: knob).offset(x: (room.size.width - knob) * part)
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            #if os(iOS)
            .gesture(DragGesture(minimumDistance: 4).onChanged { drag in
                let part = min(max((drag.location.x - knob / 2) / max(1, room.size.width - knob), 0), 1)
                let raw = Double(range.lowerBound) + Double(part) * Double(range.upperBound - range.lowerBound)
                let next = min(range.upperBound, max(range.lowerBound, Int((raw / Double(step)).rounded()) * step))
                if next != value { set(next) }
            })
            #endif
        }
        .frame(height: 28 * dp)
    }
}

private extension View {
    /// A settings tile or row: filled and outlined in the look's accent while the controller is on it.
    func panel(_ theme: BPTheme, lit: Bool, radius: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius * dp)
        return background(shape.fill(lit ? theme.chosen.color : theme.surface.color))
            .overlay(shape.strokeBorder(lit ? theme.primary.color : theme.look.inkSoft.opacity(0.3), lineWidth: (lit ? 2 : 1) * dp))
    }
}
