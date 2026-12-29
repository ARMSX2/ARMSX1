import AVFoundation

/// The menu sounds, the same clips as Android's (from obsydianx's "Interface SFX Pack 1", released CC0).
final class MenuSounds: ObservableObject {
    static let shared = MenuSounds()

    enum Event { case nav, select, submenu, back, toggleOn, toggleOff }

    @Published var enabled = UserDefaults.standard.object(forKey: "ui.menuSfx") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "ui.menuSfx") }
    }
    @Published var volume = UserDefaults.standard.object(forKey: "ui.menuSfx.volume") as? Int ?? 15 {
        didSet { UserDefaults.standard.set(volume, forKey: "ui.menuSfx.volume") }
    }
    private var players: [String: AVAudioPlayer] = [:]
    private var lastNav = Date.distantPast
    private var otherTick = false

    func play(_ event: Event) {
        guard enabled else { return }
        let clip: String
        switch event {
        case .nav:
            // A floor, so a fast walk ticks rather than buzzes, and two ticks taking turns.
            guard Date().timeIntervalSince(lastNav) >= 0.045 else { return }
            lastNav = Date()
            otherTick.toggle()
            clip = otherTick ? "sfx_nav_b" : "sfx_nav_a"
        case .select: clip = "sfx_select"
        case .submenu: clip = "sfx_submenu"
        case .back: clip = "sfx_back"
        case .toggleOn: clip = "sfx_toggle_on"
        case .toggleOff: clip = "sfx_toggle_off"
        }
        if players[clip] == nil, let url = Bundle.main.url(forResource: clip, withExtension: "wav") {
            players[clip] = try? AVAudioPlayer(contentsOf: url)
        }
        guard let player = players[clip] else { return }
        player.volume = Float(volume) / 100
        player.currentTime = 0
        player.play()
    }
}

/// Each look's own music (BigPictureMusic.cpp), made on the device the first time it is needed. It plays while Big Picture
/// and the pages opened from it are up, and stops for a game; a change of look fades from one loop to the next.
final class BigPictureMusic: ObservableObject {
    static let shared = BigPictureMusic()

    @Published var enabled = UserDefaults.standard.object(forKey: "ui.bigPicture.music") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "ui.bigPicture.music"); refresh() }
    }
    @Published var volume = UserDefaults.standard.object(forKey: "ui.bigPicture.music.volume") as? Int ?? 30 {
        didSet { UserDefaults.standard.set(volume, forKey: "ui.bigPicture.music.volume") }
    }

    private final class Loop {
        let key: String
        let node = AVAudioPlayerNode()
        var level: Float = 0
        var target: Float = 1
        init(key: String) { self.key = key }
    }

    private static let fadeSeconds: Float = 0.6
    private static let cacheSize = 3
    private let engine = AVAudioEngine()
    private let format = AVAudioFormat(standardFormatWithSampleRate: 24_000, channels: 1)
    private let renderer = DispatchQueue(label: "armsx1.bigpicture.music", qos: .utility)
    private var cache: [(key: String, music: AVAudioPCMBuffer)] = []
    private var rendering: Set<String> = []
    private var wanted: String?
    private var loops: [Loop] = []
    private var fader: Timer?

    private init() {
        let center = NotificationCenter.default
        // A call or alarm has ended, or headphones came or went: the engine stopped, so start it again.
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  AVAudioSession.InterruptionType(rawValue: raw) == .ended else { return }
            self?.restart()
        }
        center.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { [weak self] _ in self?.restart() }
    }

    /// The look whose music should play, or nil for none (Big Picture closed, a game running, the app in the background).
    func play(_ look: String?) {
        guard look != wanted else { return }
        wanted = look
        refresh()
    }

    private func refresh() {
        let key = enabled ? wanted : nil
        if let current = loops.last, current.target > 0, current.key == key { return }
        guard let key else { loops.forEach { $0.target = 0 }; startFading(); return }
        // Not made yet: the old loop keeps going until the new one is ready.
        guard let music = cache.first(where: { $0.key == key })?.music else { render(key); return }
        loops.forEach { $0.target = 0 }
        start(key, music)
    }

    private func start(_ key: String, _ music: AVAudioPCMBuffer) {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, options: .mixWithOthers)
        try? session.setActive(true)
        let loop = Loop(key: key)
        engine.attach(loop.node)
        engine.connect(loop.node, to: engine.mainMixerNode, format: music.format)
        loop.node.volume = 0
        do {
            if !engine.isRunning { try engine.start() }
        } catch {
            engine.detach(loop.node)
            AppLog.write("Big Picture music could not start: \(error.localizedDescription)")
            return
        }
        loop.node.scheduleBuffer(music, at: nil, options: .loops)
        loop.node.play()
        loops.append(loop)
        startFading()
    }

    /// The engine was stopped from outside: drop its loops and begin the wanted one again.
    private func restart() {
        guard !loops.isEmpty else { return }
        for loop in loops { loop.node.stop(); engine.detach(loop.node) }
        loops = []
        refresh()
    }

    private func render(_ key: String) {
        guard let format, rendering.insert(key).inserted else { return }
        renderer.async { [weak self] in
            // Skip a look the player has already moved past (L / R pressed quickly).
            var stillWanted = false
            DispatchQueue.main.sync { stillWanted = self?.wanted == key }
            var music: AVAudioPCMBuffer?
            var count: Int32 = 0
            if stillWanted, let samples = BPRenderMusic(key, &count) {
                if let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(count)), let out = buffer.floatChannelData?[0] {
                    for i in 0..<Int(count) { out[i] = Float(samples[i]) / 32768 }
                    buffer.frameLength = AVAudioFrameCount(count)
                    music = buffer
                }
                BPFreeMusic(samples)
            }
            DispatchQueue.main.async {
                guard let self else { return }
                self.rendering.remove(key)
                if let music {
                    self.cache.append((key, music))
                    if self.cache.count > Self.cacheSize { self.cache.removeFirst() }
                }
                // Nothing to play for this look (no memory): do not try for ever.
                if music != nil || self.wanted != key { self.refresh() }
            }
        }
    }

    private func startFading() {
        guard fader == nil, !loops.isEmpty else { return }
        let step: Float = 0.02
        let timer = Timer(timeInterval: TimeInterval(step), repeats: true) { [weak self] timer in
            guard let self else { timer.invalidate(); return }
            let master = Float(self.volume) / 100
            for loop in self.loops {
                loop.level = loop.level < loop.target ? min(loop.target, loop.level + step / Self.fadeSeconds)
                    : max(loop.target, loop.level - step / Self.fadeSeconds)
                loop.node.volume = loop.level * master
            }
            for loop in self.loops where loop.target == 0 && loop.level == 0 { loop.node.stop(); self.engine.detach(loop.node) }
            self.loops.removeAll { $0.target == 0 && $0.level == 0 }
            if self.loops.isEmpty {
                self.engine.stop()   // nothing left playing: leave the sound to the game
                timer.invalidate()
                self.fader = nil
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        fader = timer
    }
}
