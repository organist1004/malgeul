import AppKit

/// Clean, localized, non-modal notice dialog replacing raw `NSAlert.window` popups.
/// Avoids blank rows, clipped OS-default English checkboxes, and modal event-loop blocking.
final class NonModalNoticePanel: NSPanel {
    private static var activePanels: [NonModalNoticePanel] = []
    private let actionURL: URL?

    init(title: String, body: String, settings: AppSettings, actionTitle: String? = nil, actionURL: URL? = nil) {
        self.actionURL = actionURL
        let rect = NSRect(x: 0, y: 0, width: 430, height: 186)
        super.init(
            contentRect: rect,
            styleMask: [.titled, .closable],
            backing: .buffered,
            defer: false
        )
        self.title = settings.t("app.name")
        self.level = .floating
        self.isReleasedWhenClosed = false
        self.center()

        guard let content = contentView else { return }

        let titleLabel = NSTextField(labelWithString: title)
        titleLabel.font = .systemFont(ofSize: 13, weight: .semibold)
        titleLabel.textColor = .labelColor
        titleLabel.lineBreakMode = .byWordWrapping
        titleLabel.maximumNumberOfLines = 2
        titleLabel.translatesAutoresizingMaskIntoConstraints = false

        let bodyLabel = NSTextField(wrappingLabelWithString: body)
        bodyLabel.font = .systemFont(ofSize: 12)
        bodyLabel.textColor = .secondaryLabelColor
        bodyLabel.translatesAutoresizingMaskIntoConstraints = false

        let okButton = NSButton(title: settings.t("ok"), target: self, action: #selector(dismissPanel))
        okButton.bezelStyle = .rounded
        okButton.keyEquivalent = "\r"
        okButton.translatesAutoresizingMaskIntoConstraints = false

        let buttonStack = NSStackView()
        buttonStack.orientation = .horizontal
        buttonStack.spacing = 8
        buttonStack.translatesAutoresizingMaskIntoConstraints = false

        if let actionTitle, actionURL != nil {
            let openBtn = NSButton(title: actionTitle, target: self, action: #selector(handleAction))
            openBtn.bezelStyle = .rounded
            buttonStack.addArrangedSubview(openBtn)
        }
        buttonStack.addArrangedSubview(okButton)

        content.addSubview(titleLabel)
        content.addSubview(bodyLabel)
        content.addSubview(buttonStack)

        NSLayoutConstraint.activate([
            titleLabel.topAnchor.constraint(equalTo: content.topAnchor, constant: 18),
            titleLabel.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 20),
            titleLabel.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -20),

            bodyLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 8),
            bodyLabel.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 20),
            bodyLabel.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -20),

            buttonStack.topAnchor.constraint(greaterThanOrEqualTo: bodyLabel.bottomAnchor, constant: 16),
            buttonStack.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -20),
            buttonStack.bottomAnchor.constraint(equalTo: content.bottomAnchor, constant: -16)
        ])
    }

    static func show(
        title: String,
        body: String,
        settings: AppSettings,
        actionTitle: String? = nil,
        actionURL: URL? = nil,
        autoCloseAfter: TimeInterval? = 6.0
    ) {
        DispatchQueue.main.async {
            let panel = NonModalNoticePanel(
                title: title,
                body: body,
                settings: settings,
                actionTitle: actionTitle,
                actionURL: actionURL
            )
            activePanels.append(panel)
            panel.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            if let delay = autoCloseAfter {
                DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak panel] in
                    panel?.dismissPanel()
                }
            }
        }
    }

    @objc private func handleAction() {
        if let url = actionURL {
            if url == AutoPasteService.accessibilitySettingsURL {
                AutoPasteService.openAccessibilitySettings()
            } else {
                NSWorkspace.shared.open(url)
            }
        }
        dismissPanel()
    }

    @objc private func dismissPanel() {
        orderOut(nil)
        close()
        Self.activePanels.removeAll { $0 === self }
    }
}

/// Row 136 Send Log helper (NEVER displays logs inline on screen).
/// Supports: 1) macOS Share Sheet, 2) Telegram bot (`@sulhee_log_bot`), 3) Email (`mailto:`), 4) Plain-text clipboard copy.
enum LogExportHelper {
    private static var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
    }

    private static var buildNumber: String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "16"
    }

    static func shareLog(relativeTo anchorView: NSView?, settings: AppSettings) {
        guard let fileURL = DiagnosticsLogStore.shared.writeExportFile(appVersion: appVersion, buildNumber: buildNumber) else {
            showNotice(title: settings.t("log_empty_title"), body: settings.t("log_empty_body"), settings: settings)
            return
        }
        if let view = anchorView {
            let picker = NSSharingServicePicker(items: [fileURL])
            picker.show(relativeTo: view.bounds, of: view, preferredEdge: .minY)
        } else {
            NSWorkspace.shared.activateFileViewerSelecting([fileURL])
        }
    }

    static func sendViaTelegram(settings: AppSettings) {
        guard let payload = DiagnosticsLogStore.shared.buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            showNotice(title: settings.t("log_empty_title"), body: settings.t("log_empty_body"), settings: settings)
            return
        }
        AutoPasteService.copyOnly(payload)
        NSWorkspace.shared.open(DiagnosticsLogStore.telegramBotURL)
        showNotice(title: settings.t("log_telegram_copied_title"), body: settings.t("log_telegram_copied_body"), settings: settings)
    }

    static func sendViaEmail(settings: AppSettings) {
        guard let payload = DiagnosticsLogStore.shared.buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            showNotice(title: settings.t("log_empty_title"), body: settings.t("log_empty_body"), settings: settings)
            return
        }
        let subject = "[Malgeul macOS v\(appVersion)] Diagnostic Log"
        let body = String(payload.prefix(4000))
        var comps = URLComponents()
        comps.scheme = "mailto"
        comps.queryItems = [
            URLQueryItem(name: "subject", value: subject),
            URLQueryItem(name: "body", value: body)
        ]
        if let url = comps.url {
            NSWorkspace.shared.open(url)
        }
    }

    static func copyLogText(settings: AppSettings) {
        guard let payload = DiagnosticsLogStore.shared.buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            showNotice(title: settings.t("log_empty_title"), body: settings.t("log_empty_body"), settings: settings)
            return
        }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(payload, forType: .string)
        showNotice(title: settings.t("log_copied_title"), body: settings.t("log_copied_body"), settings: settings)
    }

    static func showNotice(
        title: String,
        body: String,
        settings: AppSettings,
        actionTitle: String? = nil,
        actionURL: URL? = nil,
        autoCloseAfter: TimeInterval? = 5.0
    ) {
        NonModalNoticePanel.show(
            title: title,
            body: body,
            settings: settings,
            actionTitle: actionTitle,
            actionURL: actionURL,
            autoCloseAfter: autoCloseAfter
        )
    }
}
