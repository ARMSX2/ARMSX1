import SwiftUI

/// What is plugged into a controller port (EmulatorHost's setDevice:port:).
enum PortDevice: Int, CaseIterable, Identifiable {
    case controller = 0, mouse = 1, negcon = 2, lightGun = 3
    var id: Int { rawValue }
    var label: String {
        switch self {
        case .controller: return "Controller"
        case .mouse: return "PlayStation Mouse"
        case .negcon: return "neGcon"
        case .lightGun: return "Light gun (GunCon)"
        }
    }
    /// The Apple TV has no mouse support.
    static var available: [PortDevice] { allCases.filter { !Platform.isTV || $0 != .mouse } }
}

struct PortDevicePicker: View {
    let title: String
    @Binding var device: Int
    var body: some View {
        Picker(title, selection: $device) {
            ForEach(PortDevice.available) { Text($0.label).tag($0.rawValue) }
        }
    }
}

#if os(iOS)
/// The GunCon's own buttons on screen; the picture itself is what the player shoots at.
struct GunControls: View {
    let opacity: Double
    let changed: (_ a: Bool, _ b: Bool, _ reload: Bool) -> Void
    @State private var a = false
    @State private var b = false
    @State private var reload = false

    var body: some View {
        VStack {
            Spacer()
            HStack(alignment: .bottom, spacing: 16) {
                HoldButton(label: "A", held: $a)
                HoldButton(label: "B", held: $b)
                Spacer()
                HoldButton(label: "RELOAD", width: 104, held: $reload)
            }
            .padding(24)
        }
        .opacity(opacity)
        .onChange(of: a) { changed($0, b, reload) }
        .onChange(of: b) { changed(a, $0, reload) }
        .onChange(of: reload) { changed(a, b, $0) }
        .onDisappear { changed(false, false, false) }
    }
}

private struct HoldButton: View {
    let label: String
    var width: CGFloat = 64
    @Binding var held: Bool
    var body: some View {
        Text(label)
            .font(.system(size: 17, weight: .bold))
            .foregroundColor(.white)
            .frame(width: width, height: 64)
            .background(RoundedRectangle(cornerRadius: 32).fill(Color.white.opacity(held ? 0.45 : 0.18)))
            .overlay(RoundedRectangle(cornerRadius: 32).stroke(Color.white.opacity(0.5), lineWidth: 1))
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in if !held { held = true } }.onEnded { _ in held = false })
            .accessibilityLabel(label)
    }
}
#endif
