import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Brand Lavender v4 design tokens aligned with PPT2Pro_Lavender_Redesign_Proposal_v4.html
/// Automatic light/dark adaptation with WCAG AA+ contrast pairs.
enum BrandTheme {
    // MARK: - Radii (4-tier unified scale)
    static let radiusControl: CGFloat = 8
    static let radiusPanel: CGFloat = 12
    static let radiusWindow: CGFloat = 16
    static let radiusPill: CGFloat = 9999

    // MARK: - Dynamic Colors
    static let surface = dynamicColor(light: 0xF9F7FC, dark: 0x13101C)
    static let surfaceCard = dynamicColor(light: 0xFFFFFF, dark: 0x1C1729)
    static let surfaceSubtle = dynamicColor(light: 0xF1EDF8, dark: 0x241D35)
    static let border = dynamicColor(light: 0xDFD8EE, dark: 0x322949)
    static let ink = dynamicColor(light: 0x1F1930, dark: 0xF2EEF9)
    static let muted = dynamicColor(light: 0x594E73, dark: 0xA99FC2)

    static let accentAction = dynamicColor(light: 0x5F49A6, dark: 0x725BC4)
    static let accentText = dynamicColor(light: 0x473580, dark: 0xA594E8)
    static let accentSoft = dynamicColor(light: 0xEBE5F7, dark: 0x282040)

    static let queuedFG = dynamicColor(light: 0x4E4466, dark: 0xC4BADB)
    static let queuedBG = dynamicColor(light: 0xF1EDF8, dark: 0x241D35)

    static let activeFG = dynamicColor(light: 0x473580, dark: 0xB9ABEF)
    static let activeBG = dynamicColor(light: 0xEBE5F7, dark: 0x282040)

    static let successFG = dynamicColor(light: 0x146C43, dark: 0x5AD19A)
    static let successBG = dynamicColor(light: 0xEAF6F0, dark: 0x14261F)

    static let warningFG = dynamicColor(light: 0x854D0E, dark: 0xF2C15E)
    static let warningBG = dynamicColor(light: 0xFCF4E4, dark: 0x282012)

    static let errorFG = dynamicColor(light: 0xB42318, dark: 0xF98A82)
    static let errorBG = dynamicColor(light: 0xFCEEED, dark: 0x2B1619)

    static let brandGradient = LinearGradient(
        colors: [Color(hex: 0x4F3F8C), Color(hex: 0x6351A1), Color(hex: 0x7562B4)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    private static func dynamicColor(light: UInt32, dark: UInt32) -> Color {
        #if canImport(UIKit)
        return Color(UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: 1.0
            )
        })
        #else
        return Color(hex: light)
        #endif
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0,
            opacity: 1.0
        )
    }
}
