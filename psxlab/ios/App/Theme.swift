import SwiftUI

/// ArmSX1's night palette (android/app/.../ui/theme/Color.kt and Theme.kt's NightScheme).
enum Arms {
    static let background = Color(hex: 0x0A1C36)
    static let surface = Color(hex: 0x13284A)
    static let surfaceRaised = Color(hex: 0x1A3357)
    static let outline = Color(hex: 0x2F4E76)
    static let text = Color(hex: 0xF2F6FF)
    static let textMuted = Color(hex: 0x9BAAC0)
    static let primary = Color(hex: 0x73A8FF)
    static let primaryContainer = Color(hex: 0x183B73)
    static let selection = Color(hex: 0x3DA5FF)
    static let gold = Color(hex: 0xFFC857)
    /// The library's default wave colour, "ARMSX1 orange".
    static let wave = Color(hex: 0xF35112)
}

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 255) / 255, green: Double((hex >> 8) & 255) / 255,
                  blue: Double(hex & 255) / 255, opacity: alpha)
    }
}

/// Section heading in the library ("Recently Played").
struct SectionTitle: View {
    let title: String
    var body: some View {
        Text(title).font(.system(size: 22, weight: .regular)).foregroundColor(Arms.text)
    }
}

/// Pill-shaped label (ArmsComponents.StatusChip).
struct StatusChip: View {
    let text: String
    var color: Color = Arms.primary
    var body: some View {
        Text(text)
            .font(.system(size: 11, weight: .medium))
            .foregroundColor(color)
            .padding(.horizontal, 9).padding(.vertical, 5)
            .background(Capsule().fill(color.opacity(0.14)))
            .overlay(Capsule().stroke(color.opacity(0.35), lineWidth: 1))
    }
}

/// Round toolbar button with a glyph (ArmsComponents.RoundAction).
struct RoundAction: View {
    let glyph: String
    var framed = false
    var size: CGFloat = 42
    var body: some View {
        Text(glyph)
            .font(.system(size: glyph.count >= 2 ? 18 : 22, weight: .bold))
            .foregroundColor(Arms.text)
            .frame(width: size, height: size)
            .background(Group {
                if framed {
                    RoundedRectangle(cornerRadius: 14).fill(Arms.surfaceRaised.opacity(0.58))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(Arms.outline.opacity(0.30), lineWidth: 1))
                }
            })
            .contentShape(Rectangle())
    }
}
