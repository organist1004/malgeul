import Foundation
#if canImport(AppIntents)
import AppIntents

@available(iOS 16.0, *)
struct StartMalgeulDictationIntent: AppIntent {
    static var title: LocalizedStringResource = "Start Malgeul Dictation"
    static var description = IntentDescription("Opens Malgeul and starts voice recording immediately.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = true

    func perform() async throws -> some IntentResult {
        SharedDictationBridge.requestAutoRecord(source: "app_intent")
        await MainActor.run {
            NotificationCenter.default.post(
                name: .malgeulTriggerAutoRecord,
                object: nil,
                userInfo: ["source": "app_intent"]
            )
        }
        return .result()
    }
}

@available(iOS 16.0, *)
struct CopyLatestTranscriptIntent: AppIntent {
    static var title: LocalizedStringResource = "Copy Latest Transcript"
    static var description = IntentDescription("Copies the most recent Malgeul transcription to the local clipboard for 2 minutes.")
    static var openAppWhenRun: Bool = false
    static var isDiscoverable: Bool = true

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let isKorean = (Locale.preferredLanguages.first ?? "en").lowercased().hasPrefix("ko")
        guard let latest = SharedDictationBridge.loadLatestTranscript() else {
            let msg = isKorean ? "저장된 최근 전사 결과가 없습니다." : "No recent transcription found."
            return .result(dialog: IntentDialog(stringLiteral: msg))
        }
        await MainActor.run {
            PasteboardHelper.copyTemporarily(latest)
        }
        let msg = isKorean
            ? "최근 전사 결과를 클립보드에 2분간 복사했습니다."
            : "Copied the latest transcript to your local clipboard for 2 minutes."
        return .result(dialog: IntentDialog(stringLiteral: msg))
    }
}

@available(iOS 16.0, *)
struct MalgeulShortcuts: AppShortcutsProvider {
    static var shortcutTileColor: ShortcutTileColor = .purple

    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: StartMalgeulDictationIntent(),
            phrases: [
                "Start dictation in \(.applicationName)",
                "Dictate with \(.applicationName)",
                "Open \(.applicationName) and record",
                "\(.applicationName) 받아쓰기 시작",
                "\(.applicationName) 녹음 시작"
            ],
            shortTitle: "Dictate",
            systemImageName: "mic.fill"
        )
        AppShortcut(
            intent: CopyLatestTranscriptIntent(),
            phrases: [
                "Copy latest transcript from \(.applicationName)",
                "\(.applicationName) 최근 전사 복사"
            ],
            shortTitle: "Copy Latest",
            systemImageName: "doc.on.doc"
        )
    }
}
#endif
