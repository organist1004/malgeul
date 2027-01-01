import SwiftUI

enum BadgeTone {
    case queued, active, success, warning, error

    var foreground: Color {
        switch self {
        case .queued: return BrandTheme.queuedFG
        case .active: return BrandTheme.activeFG
        case .success: return BrandTheme.successFG
        case .warning: return BrandTheme.warningFG
        case .error: return BrandTheme.errorFG
        }
    }

    var background: Color {
        switch self {
        case .queued: return BrandTheme.queuedBG
        case .active: return BrandTheme.activeBG
        case .success: return BrandTheme.successBG
        case .warning: return BrandTheme.warningBG
        case .error: return BrandTheme.errorBG
        }
    }
}

struct StatusBadge: View {
    let text: String
    let tone: BadgeTone

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundColor(tone.foreground)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(Capsule().fill(tone.background))
    }
}
