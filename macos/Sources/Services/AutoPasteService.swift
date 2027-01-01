import AppKit
import ApplicationServices
import CoreGraphics

enum DeliveryOutcome {
    case inserted
    case copied
}

/// Safe Accessibility Auto-Paste with optional auto-Enter and conditional clipboard restore.
/// Never sends Enter on copy-only fallback, and never overwrites the clipboard if the user copied something else.
enum AutoPasteService {
    static let accessibilitySettingsURL = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility")!

    private static var hasPromptedInSession = false
    private static var lastKnownTrusted: Bool = AXIsProcessTrusted()

    static var macOSMajorVersion: Int {
        ProcessInfo.processInfo.operatingSystemVersion.majorVersion
    }

    static var isMacOS27OrLater: Bool {
        macOSMajorVersion >= 27
    }

    static var isAccessibilityTrusted: Bool {
        AXIsProcessTrusted()
    }

    static var permissionTitleKey: String {
        isMacOS27OrLater ? "ax_permission_title_macos27" : "ax_permission_title"
    }

    static var permissionGuideKey: String {
        isMacOS27OrLater ? "ax_permission_guide_macos27" : "ax_permission_guide"
    }

    static var openSettingsTitleKey: String {
        isMacOS27OrLater ? "settings_open_ax_macos27" : "settings_open_ax"
    }

    static var missingStatusKey: String {
        isMacOS27OrLater ? "ax_status_missing_macos27" : "ax_status_missing"
    }

    @discardableResult
    static func ensureAccessibilityPermission(prompt: Bool) -> Bool {
        let trustedNow = AXIsProcessTrusted()
        if trustedNow {
            return true
        }
        guard prompt else {
            return false
        }
        let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        let trusted = AXIsProcessTrustedWithOptions(options)
        DiagnosticsLogStore.shared.record(
            category: "ax",
            event: "prompt_requested os_major=\(macOSMajorVersion) trusted=\(trusted)"
        )
        return trusted
    }

    @discardableResult
    static func requestAccessibilityAccess() -> Bool {
        hasPromptedInSession = true
        return ensureAccessibilityPermission(prompt: true)
    }

    @discardableResult
    static func promptAccessibilityIfNeededOnce() -> Bool {
        if AXIsProcessTrusted() {
            return true
        }
        guard !hasPromptedInSession else {
            return false
        }
        hasPromptedInSession = true
        return ensureAccessibilityPermission(prompt: true)
    }

    @discardableResult
    static func refreshAccessibilityTrustOnActivate() -> (trusted: Bool, transitionedToTrusted: Bool) {
        let trusted = AXIsProcessTrusted()
        let transitioned = (!lastKnownTrusted && trusted)
        lastKnownTrusted = trusted
        DiagnosticsLogStore.shared.record(
            category: "ax",
            event: "became_active trusted=\(trusted) transitioned=\(transitioned)"
        )
        return (trusted, transitioned)
    }

    static func openAccessibilitySettings() {
        DiagnosticsLogStore.shared.record(
            category: "ax",
            event: "open_settings os_major=\(macOSMajorVersion) trusted=\(isAccessibilityTrusted)"
        )
        NSWorkspace.shared.open(accessibilitySettingsURL)
    }

    static func copyOnly(_ text: String) {
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(text, forType: .string)
    }

    @discardableResult
    static func deliver(text: String, autoPasteEnabled: Bool, autoSendEnter: Bool = false) -> DeliveryOutcome {
        let pb = NSPasteboard.general
        let savedItems = snapshotPasteboard(pb)

        pb.clearContents()
        pb.setString(text, forType: .string)
        let writtenChangeCount = pb.changeCount

        guard autoPasteEnabled && isAccessibilityTrusted else {
            DiagnosticsLogStore.shared.record(
                category: "paste",
                event: "copied_only enabled=\(autoPasteEnabled) ax=\(isAccessibilityTrusted)"
            )
            return .copied
        }

        postKey(virtualKey: 0x09, flags: .maskCommand) // Cmd+V
        DiagnosticsLogStore.shared.record(category: "paste", event: "cmd_v_posted auto_enter=\(autoSendEnter)")

        if autoSendEnter {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.16) {
                postKey(virtualKey: 0x24, flags: []) // Return
                DiagnosticsLogStore.shared.record(category: "paste", event: "enter_posted")
            }
        }

        let restoreDelay: TimeInterval = autoSendEnter ? 0.42 : 0.35
        DispatchQueue.main.asyncAfter(deadline: .now() + restoreDelay) {
            if pb.changeCount == writtenChangeCount {
                restorePasteboard(pb, items: savedItems)
            }
        }
        return .inserted
    }

    private static func postKey(virtualKey: CGKeyCode, flags: CGEventFlags) {
        guard let source = CGEventSource(stateID: .hidSystemState) else { return }
        let keyDown = CGEvent(keyboardEventSource: source, virtualKey: virtualKey, keyDown: true)
        keyDown?.flags = flags
        let keyUp = CGEvent(keyboardEventSource: source, virtualKey: virtualKey, keyDown: false)
        keyUp?.flags = flags
        keyDown?.post(tap: .cghidEventTap)
        keyUp?.post(tap: .cghidEventTap)
    }

    private static func snapshotPasteboard(_ pb: NSPasteboard) -> [[NSPasteboard.PasteboardType: Data]] {
        guard let items = pb.pasteboardItems else { return [] }
        return items.map { item in
            var dict: [NSPasteboard.PasteboardType: Data] = [:]
            for type in item.types {
                if let data = item.data(forType: type) {
                    dict[type] = data
                }
            }
            return dict
        }
    }

    private static func restorePasteboard(_ pb: NSPasteboard, items: [[NSPasteboard.PasteboardType: Data]]) {
        pb.clearContents()
        guard !items.isEmpty else { return }
        let restored: [NSPasteboardItem] = items.map { dict in
            let item = NSPasteboardItem()
            for (type, data) in dict {
                item.setData(data, forType: type)
            }
            return item
        }
        pb.writeObjects(restored)
    }
}
