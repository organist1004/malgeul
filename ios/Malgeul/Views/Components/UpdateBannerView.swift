import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Unified top banner UI for Row 126 update & urgent notice standard.
struct UpdateBannerView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var updateChecker: UpdateChecker

    var body: some View {
        if let decision = updateChecker.activeDecision {
            let isKorean = L10n.resolvedLanguageCode(for: settings.selectedLanguage) == "ko"
            let bgColor = decision.isUrgent ? BrandTheme.errorBG : BrandTheme.accentSoft
            let badgeTone: BadgeTone = decision.isUrgent ? .error : .active
            let badgeKey = decision.isUrgent ? "update_urgent_badge" : "update_available_badge"

            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .center, spacing: 8) {
                    StatusBadge(text: settings.t(badgeKey), tone: badgeTone)
                    Text(decision.title(korean: isKorean))
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(BrandTheme.ink)
                        .lineLimit(2)
                    Spacer()
                }

                let summary = decision.summary(korean: isKorean)
                if !summary.isEmpty {
                    Text(summary)
                        .font(.caption)
                        .foregroundColor(BrandTheme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HStack(spacing: 8) {
                    if let url = URL(string: decision.downloadURL), !decision.downloadURL.isEmpty {
                        Button(settings.t("update_btn_now")) {
                            openURL(url)
                        }
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(decision.isUrgent ? BrandTheme.errorFG : BrandTheme.accentAction)
                        .foregroundColor(.white)
                        .clipShape(RoundedRectangle(cornerRadius: BrandTheme.radiusControl))
                    }

                    if let notes = URL(string: decision.notesURL), !decision.notesURL.isEmpty {
                        Button(settings.t("update_btn_notes")) {
                            openURL(notes)
                        }
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(BrandTheme.surfaceCard)
                        .foregroundColor(BrandTheme.accentText)
                        .clipShape(RoundedRectangle(cornerRadius: BrandTheme.radiusControl))
                    }

                    Spacer()

                    Button(settings.t("update_btn_dismiss")) {
                        updateChecker.dismissActiveBanner()
                    }
                    .font(.caption.weight(.medium))
                    .foregroundColor(BrandTheme.muted)
                }
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                    .fill(bgColor)
                    .overlay(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                            .stroke(decision.isUrgent ? BrandTheme.errorFG.opacity(0.4) : BrandTheme.border, lineWidth: 1)
                    )
            )
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 4)
        }
    }

    private func openURL(_ url: URL) {
        #if canImport(UIKit)
        UIApplication.shared.open(url)
        #endif
    }
}
