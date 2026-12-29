import SwiftUI

/// Controls & Hotkeys: which controller button and keyboard key drive each PlayStation button, the hotkeys,
/// fast-forward speed and the on-screen pause and quick buttons.
struct InputSettingsView: View {
    @ObservedObject private var settings = InputSettings.shared
    @State private var capturing: CaptureTarget?
    @State private var confirmReset = false

    enum CaptureTarget: Equatable { case control(PSXControl), hotkey(HotkeyAction) }

    var body: some View {
        List {
            Section(header: Text("Display")) { DisplayOptionsRow() }
            Section(header: Text("Multiplayer"), footer: Text("Multitap changes apply when opening a game. Enable only for compatible games.")) { MultitapOptionsRow() }
            #if os(iOS)
            Section(header: Text("Touch controls")) {
                TouchControlOpacityRow()
                NavigationLink("Custom touch layout") { TouchLayoutEditor() }
            }
            Section(header: Text("Mouse"), footer: Text("Use a Magic Mouse, trackpad or other mouse as a PlayStation Mouse, in games made for one. Controllers use the other port. For a single game, set it in the pause menu's per-game settings.")) { MouseOptionsRow() }
            #endif

            Section(header: Text("Hotkeys on a controller"),
                    footer: Text("Hold the hotkey button and press the action's button. A quick press of the hotkey button on its own still reaches the game, and so does holding it without pressing anything else.")) {
                Picker("Hotkey button", selection: $settings.config.hotkeyModifier) {
                    ForEach(PadButton.allCases) { Text($0.label).tag($0) }
                }
                ForEach(HotkeyAction.allCases.filter { $0 != .pauseMenu }) { action in
                    Picker(action.label, selection: padHotkey(action)) {
                        Text("None").tag(PadButton?.none)
                        ForEach(PadButton.allCases.filter { $0 != settings.config.hotkeyModifier }) { Text("+ \($0.label)").tag(PadButton?.some($0)) }
                    }
                }
                Toggle("Home button opens the pause menu", isOn: $settings.config.pauseOnHome)
                Toggle("L3 + R3 open the pause menu", isOn: $settings.config.pauseOnStickClicks)
            }

            Section(header: Text("Hotkeys on a keyboard"), footer: Text("Tap a row, then press the key to use. Keys used for hotkeys are not sent to the game.")) {
                ForEach(HotkeyAction.allCases) { action in
                    keyRow(action.label, settings.config.keyHotkeys[action], target: .hotkey(action)) { settings.config.keyHotkeys[action] = nil }
                }
            }

            Section(header: Text("Fast-forward")) {
                Picker("Speed", selection: $settings.config.fastForwardSpeed) {
                    Text("2×").tag(2); Text("3×").tag(3); Text("4×").tag(4); Text("As fast as possible").tag(0)
                }
            }

            #if os(iOS)
            Section(header: Text("On screen"), footer: Text("With the pause button hidden, tapping the top middle of the screen still opens the pause menu, and so do the Home button, L3 + R3 and Esc.")) {
                Toggle("Pause button", isOn: $settings.config.showPauseButton)
                Toggle("Quick buttons", isOn: $settings.config.quickButtons)
            }
            #endif

            Section(footer: Text("For controllers with vibration, in games that support the DualShock.")) {
                Toggle("Controller vibration", isOn: $settings.config.vibration)
            }

            Section(header: Text("Controller buttons"), footer: Text("Controllers are assigned in connection order, up to the selected Multitap capacity.")) {
                ForEach(PSXControl.allCases) { control in
                    Picker(control.label, selection: padButton(control)) {
                        Text("None").tag(PadButton?.none)
                        ForEach(PadButton.allCases) { Text($0.label).tag(PadButton?.some($0)) }
                    }
                }
            }

            Section(header: Text("Keyboard keys"), footer: Text("Tap a row, then press the key to use. The keyboard plays as player 1.")) {
                ForEach(PSXControl.allCases) { control in
                    keyRow(control.label, settings.config.keys[control], target: .control(control)) { settings.config.keys[control] = nil }
                }
            }

            Section {
                Button("Reset Controls to Defaults", role: .destructive) { confirmReset = true }
            }
        }
        .navigationTitle("Controls & Hotkeys")
        .inlineNavigationTitle()
        .confirmationDialog("Reset every button, key and hotkey?", isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Reset", role: .destructive) { settings.reset() }
        }
        .onDisappear { KeyboardInput.shared.capture = nil }
    }

    private func padHotkey(_ action: HotkeyAction) -> Binding<PadButton?> {
        Binding(get: { settings.config.padHotkeys[action] }, set: { settings.config.padHotkeys[action] = $0 })
    }

    private func padButton(_ control: PSXControl) -> Binding<PadButton?> {
        Binding(get: { settings.config.pad[control] }, set: { settings.config.pad[control] = $0 })
    }

    @ViewBuilder
    private func keyRow(_ title: String, _ key: Int?, target: CaptureTarget, clear: @escaping () -> Void) -> some View {
        Button {
            if capturing == target { capturing = nil; KeyboardInput.shared.capture = nil; return }
            capturing = target
            KeyboardInput.shared.capture = { code in
                switch target {
                case .control(let control): settings.config.keys[control] = code
                case .hotkey(let action): settings.config.keyHotkeys[action] = code
                }
                AppLog.write("key \(KeyName.name(code)) assigned")
                capturing = nil
            }
        } label: {
            HStack {
                Text(title).foregroundColor(.primary)
                Spacer()
                if capturing == target {
                    Text("Press a key…").foregroundColor(.accentColor)
                } else {
                    Text(key.map(KeyName.name) ?? "None").foregroundColor(.secondary)
                }
            }
        }
        #if os(iOS)
        .swipeActions { Button("Clear", role: .destructive, action: clear) }
        #else
        // tvOS has no swipe actions: press and hold the row instead.
        .contextMenu { Button("Clear", role: .destructive, action: clear) }
        #endif
    }
}

#if os(iOS)
/// Shared preference used by both the library settings and the in-game pause menu.
struct TouchControlOpacityRow: View {
    @AppStorage("touchControlOpacity") private var opacity = 0.75

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Touch control opacity")
                Spacer()
                Text("\(Int((opacity * 100).rounded()))%")
                    .foregroundColor(.secondary)
                    .monospacedDigit()
            }
            Slider(value: $opacity, in: 0...1, step: 0.05)
                .accessibilityLabel("Touch control opacity")
                .accessibilityValue("\(Int((opacity * 100).rounded())) percent")
            Text("0% hides the controls without disabling touch input.")
                .font(.caption)
                .foregroundColor(.secondary)
            Button("Reset opacity") { opacity = 0.75 }
        }
    }
}
#endif

/// Pictures shown for each game frame, counting the real one; Max (0) fills every display refresh.
struct FrameGenerationMultiplierPicker: View {
    @Binding var multiplier: Int
    var body: some View {
        Picker("Frame generation multiplier", selection: $multiplier) {
            Text("2×").tag(2)
            Text("3×").tag(3)
            Text("4×").tag(4)
            Text("Max").tag(0)
        }
    }
}

struct DisplayOptionsRow: View {
    @AppStorage("integerScaling") private var integerScaling = false
    @AppStorage("pictureAspect") private var aspect = "4:3"
    @AppStorage("frameGeneration") private var frameGeneration = false
    @AppStorage("frameGenerationMultiplier") private var multiplier = 0
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Toggle("Frame generation", isOn: $frameGeneration)
            Text("Adds in-between pictures when a game runs at 30 or 20 fps, and on 120 Hz screens. Motion looks smoother, with up to one game frame more delay. Off during fast-forward.")
                .font(.caption).foregroundColor(.secondary)
        }
        if frameGeneration {
            FrameGenerationMultiplierPicker(multiplier: $multiplier)
            Text("Pictures shown for each game frame, counting the real one. The screen sets the ceiling: 4× needs 120 Hz for a 30 fps game. A lower value saves power.")
                .font(.caption).foregroundColor(.secondary)
        }
        Toggle("Integer scaling", isOn: $integerScaling)
        Picker("Aspect ratio", selection: $aspect) {
            Text("Original 4:3").tag("4:3")
            Text("16:9").tag("16:9")
            Text("Stretch to fill").tag("Stretch")
        }
    }
}
#if os(iOS)
struct MousePortPicker: View {
    @Binding var port: Int
    var body: some View {
        Picker("PlayStation Mouse", selection: $port) {
            Text("Off").tag(0); Text("Port 1").tag(1); Text("Port 2").tag(2)
        }
    }
}
struct MouseOptionsRow: View {
    @AppStorage("mousePort") private var port = 0
    @AppStorage("mouseSpeed") private var speed = 1.0
    var body: some View {
        MousePortPicker(port: $port)
        HStack {
            Text("Mouse speed")
            Slider(value: $speed, in: 0.25...3, step: 0.25)
            Text(String(format: "%.2f×", speed)).monospacedDigit().foregroundColor(.secondary)
        }
    }
}
#endif
struct MultitapOptionsRow: View {
    @AppStorage("multitapMask") private var mask = 0
    var body: some View {
        Picker("Multitap", selection: $mask) {
            Text("Disabled (2 players)").tag(0)
            Text("Port 1 (5 players)").tag(1)
            Text("Port 2 (5 players)").tag(2)
            Text("Both (8 players)").tag(3)
        }
    }
}
