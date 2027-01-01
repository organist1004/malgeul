import SwiftUI
import Combine

@MainActor
final class DictationLaunchCoordinator: ObservableObject {
    @Published var selectedTab: Int = 0
    @Published var pendingAutoRecordToken: UUID?
    @Published var lastLaunchSource: String?

    func triggerAutoRecord(source: String) {
        selectedTab = 0
        lastLaunchSource = source
        pendingAutoRecordToken = UUID()
        DiagnosticsLogStore.shared.record(category: "handoff", event: "auto_record_triggered source=\(source)")
    }

    func consumeAutoRecordToken() {
        pendingAutoRecordToken = nil
    }
}

@main
struct MalgeulApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var settings = AppSettings()
    @StateObject private var history = HistoryStore()
    @StateObject private var updateChecker = UpdateChecker.shared
    @StateObject private var launchCoordinator = DictationLaunchCoordinator()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(settings)
                .environmentObject(history)
                .environmentObject(updateChecker)
                .environmentObject(launchCoordinator)
                .environment(\.locale, L10n.localeFor(language: settings.selectedLanguage))
                .onOpenURL { url in
                    handleIncomingURL(url)
                }
                .onReceive(NotificationCenter.default.publisher(for: .malgeulTriggerAutoRecord)) { note in
                    let source = (note.userInfo?["source"] as? String) ?? "app_intent"
                    _ = SharedDictationBridge.consumePendingAutoRecord()
                    launchCoordinator.triggerAutoRecord(source: source)
                }
                .onChange(of: scenePhase) { phase in
                    if phase == .active, let source = SharedDictationBridge.consumePendingAutoRecord() {
                        launchCoordinator.triggerAutoRecord(source: source)
                    }
                }
                .task {
                    history.recoverOnStartup(language: settings.selectedLanguage)
                    if let source = SharedDictationBridge.consumePendingAutoRecord() {
                        launchCoordinator.triggerAutoRecord(source: source)
                    }
                    updateChecker.checkOnLaunchIfDue()
                }
        }
    }

    private func handleIncomingURL(_ url: URL) {
        guard url.scheme?.lowercased() == SharedDictationBridge.urlScheme,
              url.host?.lowercased() == SharedDictationBridge.dictateHost else {
            return
        }
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let source = components?.queryItems?.first(where: { $0.name == "source" })?.value ?? "url_scheme"
        _ = SharedDictationBridge.consumePendingAutoRecord()
        launchCoordinator.triggerAutoRecord(source: source)
    }
}
