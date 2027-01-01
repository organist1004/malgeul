import SwiftUI

struct WaveformView: View {
    let samples: [CGFloat]
    let isActive: Bool
    var tint: Color = BrandTheme.accentText

    var body: some View {
        HStack(spacing: 4) {
            ForEach(Array(samples.enumerated()), id: \.offset) { _, value in
                Capsule()
                    .fill(isActive ? tint : BrandTheme.border)
                    .frame(width: 4, height: max(6, value * 56))
                    .animation(.easeOut(duration: 0.08), value: value)
            }
        }
        .frame(height: 60)
        .frame(maxWidth: .infinity)
        .accessibilityHidden(true)
    }
}
