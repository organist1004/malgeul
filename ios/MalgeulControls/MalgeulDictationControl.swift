import Foundation
#if canImport(SwiftUI)
import SwiftUI
#endif
#if canImport(WidgetKit)
import WidgetKit
#endif
#if canImport(AppIntents)
import AppIntents
#endif

/// Control Center one-tap dictation launch intent for iOS/iPadOS 18+ (`MalgeulControls`).
///
/// Writes the pending auto-record flag into App Group `group.com.sulhee.malgeul`
/// and opens the host `Malgeul` app immediately without manual Shortcut setup.
#if canImport(AppIntents)
@available(iOS 18.0, *)
struct LaunchMalgeulControlIntent: AppIntent {
    static var title: LocalizedStringResource = "Start Malgeul Dictation"
    static var description = IntentDescription("Opens Malgeul from Control Center and starts recording immediately.")
    static var openAppWhenRun: Bool = true

    func perform() async throws -> some IntentResult {
        SharedDictationBridge.requestAutoRecord(source: "control_center")
        return .result()
    }
}
#endif

/// iOS/iPadOS 18+ Control Center `ControlWidget` button for one-tap dictation.
/// Properly gated with `@available(iOS 18.0, *)` so older iOS 16-17 targets still build.
#if canImport(WidgetKit) && canImport(AppIntents) && canImport(SwiftUI)
@available(iOS 18.0, *)
struct MalgeulDictationControl: ControlWidget {
    static let kind: String = "com.sulhee.malgeul.control.dictate"

    private var isKorean: Bool {
        (Locale.preferredLanguages.first ?? "en").lowercased().hasPrefix("ko")
    }

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: Self.kind) {
            ControlWidgetButton(action: LaunchMalgeulControlIntent()) {
                Label(
                    isKorean ? "말글 받아쓰기" : "Malgeul Dictate",
                    systemImage: "mic.fill"
                )
            }
        }
        .displayName(LocalizedStringResource(stringLiteral: isKorean ? "말글 받아쓰기" : "Malgeul Dictate"))
        .description(
            LocalizedStringResource(
                stringLiteral: isKorean
                    ? "제어 센터에서 탭 한 번으로 말글 녹음을 바로 시작합니다."
                    : "Launch Malgeul straight into voice recording from Control Center."
            )
        )
    }
}
#endif
