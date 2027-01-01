import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Helper modifier implementing the Row 136 Send-Log-only 3-channel flow:
/// 1) Share sheet
/// 2) Telegram bot (`@sulhee_log_bot`)
/// 3) Email (`mailto:`)
///
/// Diagnostic logs are NEVER displayed inside the app UI.
struct LogSendActionModifier: ViewModifier {
    @EnvironmentObject var settings: AppSettings
    @Binding var isPresented: Bool

    @State private var shareItems: [Any] = []
    @State private var showShareSheet = false
    @State private var alertMessage: String?

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.1.4"
    }

    private var buildNumber: String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "9"
    }

    func body(content: Content) -> some View {
        content
            .confirmationDialog(
                settings.t("log_send_title"),
                isPresented: $isPresented,
                titleVisibility: .visible
            ) {
                Button(settings.t("log_option_share")) {
                    sendViaShare()
                }
                Button(settings.t("log_option_telegram")) {
                    sendViaTelegram()
                }
                Button(settings.t("log_option_email")) {
                    sendViaEmail()
                }
                Button(settings.t("action_cancel"), role: .cancel) {}
            } message: {
                Text(settings.t("log_send_guide"))
            }
            .sheet(isPresented: $showShareSheet) {
                #if canImport(UIKit)
                ShareSheet(items: shareItems)
                #endif
            }
            .alert(
                settings.t("log_send_title"),
                isPresented: Binding(
                    get: { alertMessage != nil },
                    set: { if !$0 { alertMessage = nil } }
                )
            ) {
                Button(settings.t("action_ok"), role: .cancel) {
                    alertMessage = nil
                }
            } message: {
                if let alertMessage {
                    Text(alertMessage)
                }
            }
    }

    private func sendViaShare() {
        if let fileURL = DiagnosticsLogStore.shared.writeExportFile(appVersion: appVersion, buildNumber: buildNumber) {
            shareItems = [fileURL]
            showShareSheet = true
        } else {
            alertMessage = settings.t("log_empty_toast")
        }
    }

    private func sendViaTelegram() {
        guard let payload = DiagnosticsLogStore.shared.buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            alertMessage = settings.t("log_empty_toast")
            return
        }
        #if canImport(UIKit)
        UIPasteboard.general.string = settings.tf("log_share_subject", appVersion) + " (\(DiagnosticsLogStore.telegramBotHandle))\n\n" + payload
        if let tgURL = URL(string: "tg://resolve?domain=sulhee_log_bot"),
           UIApplication.shared.canOpenURL(tgURL) {
            UIApplication.shared.open(tgURL)
        } else {
            alertMessage = settings.t("log_telegram_fallback")
            sendViaShare()
        }
        #endif
    }

    private func sendViaEmail() {
        guard let payload = DiagnosticsLogStore.shared.buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            alertMessage = settings.t("log_empty_toast")
            return
        }
        let subject = settings.tf("log_share_subject", appVersion)
        var components = URLComponents()
        components.scheme = "mailto"
        components.queryItems = [
            URLQueryItem(name: "subject", value: subject),
            URLQueryItem(name: "body", value: payload)
        ]
        #if canImport(UIKit)
        if let url = components.url, UIApplication.shared.canOpenURL(url) {
            UIApplication.shared.open(url)
        } else {
            alertMessage = settings.t("log_no_email_app")
        }
        #endif
    }
}

extension View {
    func logSendDialog(isPresented: Binding<Bool>) -> some View {
        modifier(LogSendActionModifier(isPresented: isPresented))
    }
}
