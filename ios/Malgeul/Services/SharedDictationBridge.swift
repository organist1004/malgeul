import Foundation

/// Shared App Group bridge connecting the main `Malgeul` app, App Intents, and `MalgeulKeyboard` extension.
///
/// Only stores the latest user-facing transcript text and lightweight handoff flags.
/// Never stores diagnostic logs (Row 136), API tokens, or raw audio files.
enum SharedDictationBridge {
    static let appGroupIdentifier = "group.com.sulhee.malgeul"
    static let urlScheme = "malgeul"
    static let dictateHost = "dictate"
    static let dictateURL = URL(string: "malgeul://dictate?source=keyboard")!

    private enum Keys {
        static let latestTranscript = "malgeul.shared.latestTranscript"
        static let latestTranscriptUpdatedAt = "malgeul.shared.latestTranscriptUpdatedAt"
        static let pendingAutoRecord = "malgeul.shared.pendingAutoRecord"
        static let pendingLaunchSource = "malgeul.shared.pendingLaunchSource"
    }

    static var sharedDefaults: UserDefaults? {
        UserDefaults(suiteName: appGroupIdentifier)
    }

    static func saveLatestTranscript(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let defaults = sharedDefaults else { return }
        defaults.set(trimmed, forKey: Keys.latestTranscript)
        defaults.set(Date().timeIntervalSince1970, forKey: Keys.latestTranscriptUpdatedAt)
    }

    static func loadLatestTranscript() -> String? {
        guard let raw = sharedDefaults?.string(forKey: Keys.latestTranscript) else {
            return nil
        }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    static func loadLatestTranscriptUpdatedAt() -> Date? {
        guard let ts = sharedDefaults?.double(forKey: Keys.latestTranscriptUpdatedAt), ts > 0 else {
            return nil
        }
        return Date(timeIntervalSince1970: ts)
    }

    static func clearLatestTranscript() {
        guard let defaults = sharedDefaults else { return }
        defaults.removeObject(forKey: Keys.latestTranscript)
        defaults.removeObject(forKey: Keys.latestTranscriptUpdatedAt)
    }

    /// Marks that the main app should jump straight to Dictation and start recording when foregrounded.
    static func requestAutoRecord(source: String = "intent") {
        let defaults = sharedDefaults ?? .standard
        defaults.set(true, forKey: Keys.pendingAutoRecord)
        defaults.set(source, forKey: Keys.pendingLaunchSource)
    }

    /// Atomically reads and clears any pending auto-record request.
    static func consumePendingAutoRecord() -> String? {
        if let shared = sharedDefaults, shared.bool(forKey: Keys.pendingAutoRecord) {
            let source = shared.string(forKey: Keys.pendingLaunchSource) ?? "intent"
            shared.set(false, forKey: Keys.pendingAutoRecord)
            shared.removeObject(forKey: Keys.pendingLaunchSource)
            return source
        }
        let standard = UserDefaults.standard
        if standard.bool(forKey: Keys.pendingAutoRecord) {
            let source = standard.string(forKey: Keys.pendingLaunchSource) ?? "intent"
            standard.set(false, forKey: Keys.pendingAutoRecord)
            standard.removeObject(forKey: Keys.pendingLaunchSource)
            return source
        }
        return nil
    }
}

extension Notification.Name {
    static let malgeulTriggerAutoRecord = Notification.Name("com.sulhee.malgeul.triggerAutoRecord")
}
