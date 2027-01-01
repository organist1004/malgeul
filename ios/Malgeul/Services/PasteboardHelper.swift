import Foundation
#if canImport(UIKit)
import UIKit
#endif
#if canImport(UniformTypeIdentifiers)
import UniformTypeIdentifiers
#endif

/// Zero-friction temporary pasteboard copy helper (Board Row 147 Phase 1).
///
/// Writes transcribed text to `UIPasteboard.general` with `localOnly: true`
/// and a short `expirationDate` (default 120 seconds) so users can paste
/// immediately without extra taps and without syncing to Universal Clipboard.
enum PasteboardHelper {
    static let defaultExpirationSeconds: TimeInterval = 120

    @discardableResult
    static func copyTemporarily(
        _ text: String,
        expirationSeconds: TimeInterval = defaultExpirationSeconds
    ) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        #if canImport(UIKit)
        var item: [String: Any] = [:]
        #if canImport(UniformTypeIdentifiers)
        item[UTType.utf8PlainText.identifier] = trimmed
        #else
        item["public.utf8-plain-text"] = trimmed
        #endif
        let options: [UIPasteboard.OptionsKey: Any] = [
            .localOnly: true,
            .expirationDate: Date().addingTimeInterval(expirationSeconds)
        ]
        UIPasteboard.general.setItems([item], options: options)
        return true
        #else
        return false
        #endif
    }
}
