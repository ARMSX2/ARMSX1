import Foundation
import GameController

/// A physical control on a game controller (GameController's extended gamepad).
enum PadButton: String, Codable, CaseIterable, Identifiable {
    case dpadUp, dpadDown, dpadLeft, dpadRight
    case a, b, x, y
    case leftShoulder, rightShoulder, leftTrigger, rightTrigger
    case leftStick, rightStick
    case menu, options, home

    var id: String { rawValue }
    var label: String {
        switch self {
        case .dpadUp: return "D-pad Up"
        case .dpadDown: return "D-pad Down"
        case .dpadLeft: return "D-pad Left"
        case .dpadRight: return "D-pad Right"
        case .a: return "A / Cross"
        case .b: return "B / Circle"
        case .x: return "X / Square"
        case .y: return "Y / Triangle"
        case .leftShoulder: return "Left shoulder (L1/LB)"
        case .rightShoulder: return "Right shoulder (R1/RB)"
        case .leftTrigger: return "Left trigger (L2/LT)"
        case .rightTrigger: return "Right trigger (R2/RT)"
        case .leftStick: return "Left stick click (L3)"
        case .rightStick: return "Right stick click (R3)"
        case .menu: return "Menu / Options / Start"
        case .options: return "View / Share / Select"
        case .home: return "Home / PS / Xbox"
        }
    }
}

/// The PlayStation buttons, in the order the settings list them.
enum PSXControl: String, Codable, CaseIterable, Identifiable {
    case up, down, left, right, cross, circle, square, triangle, l1, r1, l2, r2, l3, r3, start, select
    var id: String { rawValue }
    var label: String {
        switch self {
        case .up: return "Up"
        case .down: return "Down"
        case .left: return "Left"
        case .right: return "Right"
        case .cross: return "✕ Cross"
        case .circle: return "○ Circle"
        case .square: return "□ Square"
        case .triangle: return "△ Triangle"
        case .l1: return "L1"
        case .r1: return "R1"
        case .l2: return "L2"
        case .r2: return "R2"
        case .l3: return "L3"
        case .r3: return "R3"
        case .start: return "Start"
        case .select: return "Select"
        }
    }
    var button: PSXButton {
        switch self {
        case .up: return .up
        case .down: return .down
        case .left: return .left
        case .right: return .right
        case .cross: return .cross
        case .circle: return .circle
        case .square: return .square
        case .triangle: return .triangle
        case .l1: return .l1
        case .r1: return .r1
        case .l2: return .l2
        case .r2: return .r2
        case .l3: return .l3
        case .r3: return .r3
        case .start: return .start
        case .select: return .select
        }
    }
}

/// Things a hotkey can do while a game runs.
enum HotkeyAction: String, Codable, CaseIterable, Identifiable {
    case saveState, loadState, nextSlot, previousSlot, fastForwardHold, fastForwardToggle, pauseMenu
    var id: String { rawValue }
    var label: String {
        switch self {
        case .saveState: return "Save state"
        case .loadState: return "Load state"
        case .nextSlot: return "Next slot"
        case .previousSlot: return "Previous slot"
        case .fastForwardHold: return "Fast-forward (hold)"
        case .fastForwardToggle: return "Fast-forward (on/off)"
        case .pauseMenu: return "Pause menu"
        }
    }
}

/// Every mapping the player can change; stored as JSON in UserDefaults.
struct InputConfig: Codable, Equatable {
    /// Which controller button drives each PlayStation button (nil: none).
    var pad: [PSXControl: PadButton]
    /// Which keyboard key (HID usage code) drives each PlayStation button.
    var keys: [PSXControl: Int]
    /// The button held with a hotkey's button ("hotkey enable"), so hotkeys never collide with play.
    var hotkeyModifier: PadButton
    /// Controller button pressed with the modifier for each action (nil: no controller hotkey).
    var padHotkeys: [HotkeyAction: PadButton]
    /// Keyboard key for each action, pressed on its own.
    var keyHotkeys: [HotkeyAction: Int]
    /// Buttons that open the pause menu on their own, without the modifier.
    var pauseOnHome = true
    var pauseOnStickClicks = true
    /// Fast-forward speed: 2, 3, 4 or 0 for as fast as possible.
    var fastForwardSpeed = 3
    var quickButtons = true
    /// Optional so configs saved by 0.3.0, which lack it, still decode (nil: shown).
    var pauseButtonShown: Bool?
    /// Optional for the same reason (nil: on).
    var vibrationOn: Bool?
    var phoneVibrationOn: Bool?
    /// The iPhone vibrates while the touch controls are used.
    var phoneVibration: Bool {
        get { phoneVibrationOn ?? true }
        set { phoneVibrationOn = newValue }
    }
    var vibration: Bool {
        get { vibrationOn ?? true }
        set { vibrationOn = newValue }
    }
    var showPauseButton: Bool {
        get { pauseButtonShown ?? true }
        set { pauseButtonShown = newValue }
    }

    static let defaults = InputConfig(
        pad: [.up: .dpadUp, .down: .dpadDown, .left: .dpadLeft, .right: .dpadRight,
              .cross: .a, .circle: .b, .square: .x, .triangle: .y,
              .l1: .leftShoulder, .r1: .rightShoulder, .l2: .leftTrigger, .r2: .rightTrigger,
              .l3: .leftStick, .r3: .rightStick, .start: .menu, .select: .options],
        keys: [.up: KeyName.up, .down: KeyName.down, .left: KeyName.left, .right: KeyName.right,
               .cross: KeyName.letter("k"), .circle: KeyName.letter("l"), .square: KeyName.letter("j"), .triangle: KeyName.letter("i"),
               .l1: KeyName.letter("q"), .r1: KeyName.letter("e"), .l2: KeyName.digit(1), .r2: KeyName.digit(3),
               .l3: KeyName.letter("f"), .r3: KeyName.letter("g"), .start: KeyName.enter, .select: KeyName.backspace],
        hotkeyModifier: .options,
        padHotkeys: [.saveState: .rightShoulder, .loadState: .leftShoulder, .nextSlot: .dpadRight, .previousSlot: .dpadLeft,
                     .fastForwardHold: .rightTrigger, .fastForwardToggle: .leftTrigger],
        keyHotkeys: [.saveState: KeyName.f(1), .nextSlot: KeyName.f(2), .loadState: KeyName.f(3), .previousSlot: KeyName.f(4),
                     .fastForwardHold: KeyName.tab, .fastForwardToggle: KeyName.f(5), .pauseMenu: KeyName.escape])
}

/// Read and changed on the main thread (the UI and game input).
final class InputSettings: ObservableObject {
    static let shared = InputSettings()
    @Published var config: InputConfig { didSet { save() } }

    private init() {
        if let data = UserDefaults.standard.data(forKey: "inputConfig"), let stored = try? JSONDecoder().decode(InputConfig.self, from: data) {
            config = stored
        } else {
            config = .defaults
        }
    }
    private func save() {
        if let data = try? JSONEncoder().encode(config) { UserDefaults.standard.set(data, forKey: "inputConfig") }
    }
    func reset() { config = .defaults; AppLog.write("controls reset to defaults") }
}

/// Names of keyboard keys by HID usage code (the values GCKeyCode carries).
enum KeyName {
    static let enter = 40, escape = 41, backspace = 42, tab = 43, space = 44
    static let right = 79, left = 80, down = 81, up = 82
    static func letter(_ c: Character) -> Int { Int(c.asciiValue ?? 97) - 97 + 4 }
    static func digit(_ n: Int) -> Int { n == 0 ? 39 : 29 + n }
    static func f(_ n: Int) -> Int { n <= 12 ? 57 + n : 104 + n - 13 }

    static func name(_ code: Int) -> String {
        switch code {
        case 4...29: return String(UnicodeScalar(UInt8(code - 4 + 65)))
        case 30...38: return String(code - 29)
        case 39: return "0"
        case 40: return "Return"
        case 41: return "Esc"
        case 42: return "Delete"
        case 43: return "Tab"
        case 44: return "Space"
        case 45: return "-"
        case 46: return "="
        case 47: return "["
        case 48: return "]"
        case 49: return "\\"
        case 51: return ";"
        case 52: return "'"
        case 53: return "`"
        case 54: return ","
        case 55: return "."
        case 56: return "/"
        case 57: return "Caps Lock"
        case 58...69: return "F\(code - 57)"
        case 73: return "Insert"
        case 74: return "Home"
        case 75: return "Page Up"
        case 76: return "Forward Delete"
        case 77: return "End"
        case 78: return "Page Down"
        case 79: return "→"
        case 80: return "←"
        case 81: return "↓"
        case 82: return "↑"
        case 224: return "Left Control"
        case 225: return "Left Shift"
        case 226: return "Left Option"
        case 227: return "Left Command"
        case 228: return "Right Control"
        case 229: return "Right Shift"
        case 230: return "Right Option"
        case 231: return "Right Command"
        default: return "Key \(code)"
        }
    }
}
