import SwiftUI

/// A colour that can be blended and handed to the drawing code (SwiftUI's Color can do neither).
struct BPColor: Equatable {
    var r, g, b, a: Double
    init(_ argb: UInt32) {
        r = Double((argb >> 16) & 255) / 255
        g = Double((argb >> 8) & 255) / 255
        b = Double(argb & 255) / 255
        a = Double(argb >> 24) / 255
    }
    var color: Color { Color(.sRGB, red: r, green: g, blue: b, opacity: a) }
    func opacity(_ alpha: Double) -> Color { Color(.sRGB, red: r, green: g, blue: b, opacity: alpha) }
    func mix(_ other: BPColor, _ t: Double) -> BPColor {
        var c = self
        c.r += (other.r - r) * t
        c.g += (other.g - g) * t
        c.b += (other.b - b) * t
        c.a += (other.a - a) * t
        return c
    }
    func with(alpha: Double) -> BPColor { var c = self; c.a = alpha; return c }
    var luminance: Double {
        func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }
    var argb: UInt32 {
        func byte(_ v: Double) -> UInt32 { UInt32((min(max(v, 0), 1) * 255).rounded()) }
        return byte(a) << 24 | byte(r) << 16 | byte(g) << 8 | byte(b)
    }
}

/// One Big Picture look: the sky, the moulded panels, the text, the glow round the highlighted case, and what drifts in
/// the background (BigPictureArt.h's layers). The same fourteen as Android's BigPictureLooks.kt.
struct Look: Equatable {
    let key: String
    let name: String
    var skyTop, skyMid, skyLow: BPColor
    var panelLight, panelDark, panelEdge, panelFill, panelInk: BPColor
    var ink, inkSoft, glow, shadow, decorTint: BPColor
    let decor: Int32
    let scanlines: Bool

    init(_ key: String, _ name: String, sky: (UInt32, UInt32, UInt32), panel: (UInt32, UInt32, UInt32, UInt32, UInt32),
         ink: (UInt32, UInt32), glow: UInt32, shadow: UInt32 = 0xCC00_0000, tint: UInt32, decor: Int32, scanlines: Bool = false) {
        self.key = key
        self.name = name
        skyTop = BPColor(sky.0); skyMid = BPColor(sky.1); skyLow = BPColor(sky.2)
        panelLight = BPColor(panel.0); panelDark = BPColor(panel.1); panelEdge = BPColor(panel.2)
        panelFill = BPColor(panel.3); panelInk = BPColor(panel.4)
        self.ink = BPColor(ink.0); inkSoft = BPColor(ink.1)
        self.glow = BPColor(glow)
        self.shadow = BPColor(shadow)
        decorTint = BPColor(tint)
        self.decor = decor
        self.scanlines = scanlines
    }

    /// This look blended toward `other`; what drifts in the background is the other's (the layer itself cross-fades).
    func blended(to other: Look, _ t: Double) -> Look {
        var look = other
        for path in Look.colours { look[keyPath: path] = self[keyPath: path].mix(other[keyPath: path], t) }
        return look
    }
    private static let colours: [WritableKeyPath<Look, BPColor>] = [
        \.skyTop, \.skyMid, \.skyLow, \.panelLight, \.panelDark, \.panelEdge, \.panelFill, \.panelInk, \.ink, \.inkSoft, \.glow,
        \.shadow, \.decorTint,
    ]

    static func index(of key: String?) -> Int { all.firstIndex { $0.key == key } ?? 0 }

    static let all: [Look] = [
        // A late-90s console system menu: deep navy into slate, pale steel panels, glass panes.
        Look("steel", "Steel", sky: (0xFF05_0B1E, 0xFF1B_2D55, 0xFF4F_6489),
             panel: (0xFFC9_D1DD, 0xFF6D_7A8E, 0xFF2A_3446, 0xFFB7_C1D0, 0xFF1B_2540),
             ink: (0xFFF2_F5FA, 0xFFAE_BBD0), glow: 0xFF8F_D3FF, tint: 0xFFFF_FFFF, decor: 0, scanlines: true),
        // Near-black into violet, lilac panels, soft out-of-focus lights rising.
        Look("midnight", "Midnight", sky: (0xFF07_030F, 0xFF22_103D, 0xFF4A_1F5E),
             panel: (0xFFD6_C9E6, 0xFF5E_4C78, 0xFF1E_1430, 0xFFB3_A2CB, 0xFF23_1436),
             ink: (0xFFF7_F0FF, 0xFFC2_AEDB), glow: 0xFFE5_8CFF, tint: 0xFFFF_B8F2, decor: 1),
        // Black-teal with a glowing floor grid rolling toward you, cyan panels.
        Look("neon", "Neon", sky: (0xFF02_060A, 0xFF07_1D2A, 0xFF0E_3B4A),
             panel: (0xFF9F_E9F0, 0xFF1F_5C68, 0xFF04_161C, 0xFF6C_C7D2, 0xFF04_222A),
             ink: (0xFFE9_FEFF, 0xFF7F_D9E3), glow: 0xFF3F_F2FF, tint: 0xFF3F_F2FF, decor: 2, scanlines: true),
        // Dusk: deep red into burnt orange, warm sand panels, slow ribbons of light.
        Look("ember", "Ember", sky: (0xFF14_0504, 0xFF4A_140B, 0xFFB0_481A),
             panel: (0xFFF2_D5B8, 0xFF8E_5A3C, 0xFF3A_1A0E, 0xFFDD_B08A, 0xFF3A_160A),
             ink: (0xFFFF_F4E8, 0xFFF2_C29A), glow: 0xFFFF_B25C, tint: 0xFFFF_C27A, decor: 3),
        // Daylight: pale sky, white panels, dark text, snow falling.
        Look("arctic", "Arctic", sky: (0xFF8D_B8E2, 0xFFCA_DFF2, 0xFFF2_F7FC),
             panel: (0xFFFF_FFFF, 0xFFB2_C4D8, 0xFF7F_93AA, 0xFFE6_EEF7, 0xFF1E_3550),
             ink: (0xFF14_273D, 0xFF45_607E), glow: 0xFF3E_9BFF, shadow: 0x80FF_FFFF, tint: 0xFFFF_FFFF, decor: 4),
        // The holidays, in calendar order.
        // New Year: midnight blue, gold panels, fireworks.
        Look("newyear", "New Year", sky: (0xFF02_030A, 0xFF0B_1030, 0xFF1F_1A45),
             panel: (0xFFF6_E7B8, 0xFF9C_7A2E, 0xFF3A_2A08, 0xFFE3_C878, 0xFF2A_1E05),
             ink: (0xFFFF_F8E6, 0xFFE8_D39A), glow: 0xFFFF_D36B, tint: 0xFFFF_D36B, decor: 5),
        // Lunar New Year: deep red, gold panels, red lanterns.
        Look("lunar", "Lunar New Year", sky: (0xFF1A_0204, 0xFF5A_0A10, 0xFF9A_1B1B),
             panel: (0xFFFB_E3A6, 0xFFB0_7A1E, 0xFF4A_1A04, 0xFFF0_C661, 0xFF5A_0A0A),
             ink: (0xFFFF_F4DC, 0xFFF7_CB7A), glow: 0xFFFF_C94D, tint: 0xFFE8_231F, decor: 6),
        // Valentine's: wine into rose, pink panels, hearts rising.
        Look("valentine", "Valentine's", sky: (0xFF1A_0510, 0xFF5C_1232, 0xFFB0_406A),
             panel: (0xFFFF_E1EA, 0xFFC0_607E, 0xFF4A_1024, 0xFFF6_B5C8, 0xFF4A_0F24),
             ink: (0xFFFF_F0F5, 0xFFF7_B3C8), glow: 0xFFFF_7FA8, tint: 0xFFFF_6F9C, decor: 7),
        // St Patrick's: deep green into emerald, gold glow, shamrocks.
        Look("stpatrick", "St Patrick's", sky: (0xFF02_120A, 0xFF0A_3A20, 0xFF1F_7A40),
             panel: (0xFFE4_F5D4, 0xFF5E_8F45, 0xFF0F_2A12, 0xFFC2_E3A2, 0xFF0F_2E14),
             ink: (0xFFF2_FFF0, 0xFFB5_E3A0), glow: 0xFFFF_D86B, tint: 0xFF6B_D86B, decor: 8),
        // Easter: a light pastel sky, lavender into soft yellow, painted eggs.
        Look("easter", "Easter", sky: (0xFFB9_A6E8, 0xFFDC_CFF5, 0xFFF4_F0D8),
             panel: (0xFFFF_FFFF, 0xFFC8_B8E6, 0xFF8A_78B8, 0xFFF2_ECFF, 0xFF3A_2A66),
             ink: (0xFF2E_2350, 0xFF5E_4E8E), glow: 0xFFFF_B0D6, shadow: 0x80FF_FFFF, tint: 0xFFFF_FFFF, decor: 9),
        // Halloween: black-purple into an orange horizon, pumpkin panels, moon and bats.
        Look("halloween", "Halloween", sky: (0xFF06_020C, 0xFF26_103A, 0xFF8A_3A0A),
             panel: (0xFFFF_C27A, 0xFF8A_3E0A, 0xFF1E_0A02, 0xFFF0_9A3A, 0xFF1E_0A02),
             ink: (0xFFFF_F0E0, 0xFFF7_A85A), glow: 0xFFFF_8A1E, tint: 0xFFFF_F2C2, decor: 10),
        // Harvest: brown into amber, wheat panels, falling leaves.
        Look("harvest", "Harvest", sky: (0xFF1A_0E04, 0xFF4A_2A0C, 0xFF9A_5A1A),
             panel: (0xFFF5_E2B8, 0xFF9A_6E3A, 0xFF3A_2208, 0xFFE5_C88A, 0xFF3A_2208),
             ink: (0xFFFF_F6E6, 0xFFF0_C890), glow: 0xFFFF_B347, tint: 0xFFE8_862A, decor: 11),
        // Diwali: violet into saffron, gold panels, a row of lamps.
        Look("diwali", "Diwali", sky: (0xFF12_021A, 0xFF4A_0A4A, 0xFFC2_561A),
             panel: (0xFFFF_E6B0, 0xFFB0_661A, 0xFF3A_0A2A, 0xFFF5_C26A, 0xFF4A_0A3A),
             ink: (0xFFFF_F4E0, 0xFFF7_C27A), glow: 0xFFFF_B02E, tint: 0xFFFF_C24D, decor: 13),
        // Christmas: a snowy night over pine green, cream and red panels, string lights.
        Look("christmas", "Christmas", sky: (0xFF03_081A, 0xFF0E_2340, 0xFF1E_4A3A),
             panel: (0xFFFF_F4F0, 0xFFB0_2A2A, 0xFF3A_0808, 0xFFF2_D6D0, 0xFF5A_0A0A),
             ink: (0xFFFF_FBF2, 0xFFE8_C8B0), glow: 0xFFFF_D86B, tint: 0xFFFF_FFFF, decor: 12),
    ]
}
