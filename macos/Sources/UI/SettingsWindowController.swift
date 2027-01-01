import AppKit
import Carbon

/// Native AppKit Settings window for Malgeul macOS v1.0.0.
/// Never displays diagnostic/operational logs (Row 136); exposes only the Send Log action menu.
final class SettingsWindowController: NSWindowController {
    private let settings = AppSettings.shared

    private let updateBanner = NSView()
    private let updateBannerLabel = NSTextField(labelWithString: "")
    private let serverField = NSTextField()
    private let tokenField = NSSecureTextField()
    private let tailnetCheckbox = NSButton(checkboxWithTitle: "", target: nil, action: nil)
    private let modelPopup = NSPopUpButton()
    private let formatPopup = NSPopUpButton()
    private let languagePopup = NSPopUpButton()
    private let micPopup = NSPopUpButton()
    private let wordHintsField = NSTextField()
    private let autoPasteCheckbox = NSButton(checkboxWithTitle: "", target: nil, action: nil)
    private let autoSendEnterCheckbox = NSButton(checkboxWithTitle: "", target: nil, action: nil)
    private let hudKeepVisibleCheckbox = NSButton(checkboxWithTitle: "", target: nil, action: nil)
    private let axStatusLabel = NSTextField(labelWithString: "")
    private let axButton = NSButton(title: "", target: nil, action: nil)
    private let hotKeyButton = NSButton(title: "", target: nil, action: nil)
    private let hotKeyModePopup = NSPopUpButton()
    private let wordsButton = NSButton(title: "", target: nil, action: nil)
    private let sendLogButton = NSButton(title: "", target: nil, action: nil)
    private let testConnButton = NSButton(title: "", target: nil, action: nil)
    private var customWordsController: CustomWordsWindowController?
    private let testStatusLabel = NSTextField(labelWithString: "")

    private var isCapturingHotKey = false
    private var localKeyMonitor: Any?
    private var micDevices: [AudioInputDevice] = []

    init() {
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 520, height: 648),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        window.center()
        window.isReleasedWhenClosed = false
        super.init(window: window)
        buildUI()
        refreshLocalizedStrings()
        loadValues()
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleUpdateChanged),
            name: .malgeulUpdateChanged,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleLanguageChanged),
            name: .malgeulLanguageChanged,
            object: nil
        )
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        stopHotKeyCapture()
        NotificationCenter.default.removeObserver(self)
    }

    func showAndRefresh() {
        reloadMics()
        refreshAccessibilityStatus()
        refreshUpdateBanner()
        refreshLocalizedStrings()
        showWindow(nil)
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func buildUI() {
        guard let content = window?.contentView else { return }

        let stack = NSStackView()
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        content.addSubview(stack)

        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: content.topAnchor, constant: 18),
            stack.bottomAnchor.constraint(lessThanOrEqualTo: content.bottomAnchor, constant: -18),
            stack.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 22),
            stack.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -22)
        ])

        // Row 126 unified update banner
        updateBanner.wantsLayer = true
        updateBanner.layer?.cornerRadius = 8
        updateBanner.layer?.backgroundColor = NSColor(red: 0x25/255.0, green: 0x31/255.0, blue: 0x6F/255.0, alpha: 0.92).cgColor
        updateBanner.translatesAutoresizingMaskIntoConstraints = false
        updateBanner.isHidden = true
        updateBannerLabel.textColor = .white
        updateBannerLabel.font = .systemFont(ofSize: 12, weight: .semibold)
        updateBannerLabel.lineBreakMode = .byTruncatingTail
        updateBannerLabel.translatesAutoresizingMaskIntoConstraints = false
        let dismissBtn = NSButton(title: "×", target: self, action: #selector(dismissUpdateBanner))
        dismissBtn.isBordered = false
        dismissBtn.contentTintColor = .white
        dismissBtn.translatesAutoresizingMaskIntoConstraints = false
        updateBanner.addSubview(updateBannerLabel)
        updateBanner.addSubview(dismissBtn)
        NSLayoutConstraint.activate([
            updateBanner.heightAnchor.constraint(equalToConstant: 36),
            updateBanner.widthAnchor.constraint(equalToConstant: 476),
            updateBannerLabel.leadingAnchor.constraint(equalTo: updateBanner.leadingAnchor, constant: 12),
            updateBannerLabel.centerYAnchor.constraint(equalTo: updateBanner.centerYAnchor),
            dismissBtn.trailingAnchor.constraint(equalTo: updateBanner.trailingAnchor, constant: -10),
            dismissBtn.centerYAnchor.constraint(equalTo: updateBanner.centerYAnchor),
            updateBannerLabel.trailingAnchor.constraint(lessThanOrEqualTo: dismissBtn.leadingAnchor, constant: -8)
        ])
        stack.addArrangedSubview(updateBanner)

        // Server row
        serverField.placeholderString = "http://100.x.y.z:8000"
        serverField.target = self
        serverField.action = #selector(saveServerSettings)
        serverField.widthAnchor.constraint(equalToConstant: 300).isActive = true
        stack.addArrangedSubview(row(labelKey: "settings_server", control: serverField))

        // API Token row (stored in macOS Keychain only)
        tokenField.placeholderString = "Optional Bearer Token (Keychain)"
        tokenField.target = self
        tokenField.action = #selector(saveToken)
        tokenField.widthAnchor.constraint(equalToConstant: 300).isActive = true
        stack.addArrangedSubview(row(labelKey: "settings_token", control: tokenField))

        // Tailnet toggle + test button
        tailnetCheckbox.target = self
        tailnetCheckbox.action = #selector(toggleTailnet)
        testConnButton.target = self
        testConnButton.action = #selector(handleTestConnection)
        let testRow = NSStackView(views: [tailnetCheckbox, testConnButton])
        testRow.orientation = .horizontal
        testRow.spacing = 12
        stack.addArrangedSubview(testRow)

        testStatusLabel.font = .systemFont(ofSize: 11)
        testStatusLabel.textColor = .secondaryLabelColor
        stack.addArrangedSubview(testStatusLabel)

        // Model / Format / Language
        modelPopup.target = self
        modelPopup.action = #selector(modelChanged)
        for m in TranscriptionModel.allCases {
            modelPopup.addItem(withTitle: m.shortName)
            modelPopup.lastItem?.representedObject = m.rawValue
        }
        stack.addArrangedSubview(row(labelKey: "settings_model", control: modelPopup))

        formatPopup.target = self
        formatPopup.action = #selector(formatChanged)
        stack.addArrangedSubview(row(labelKey: "settings_format", control: formatPopup))

        languagePopup.target = self
        languagePopup.action = #selector(languageChanged)
        stack.addArrangedSubview(row(labelKey: "settings_language", control: languagePopup))

        // Word hints
        wordHintsField.target = self
        wordHintsField.action = #selector(saveWordHints)
        wordHintsField.widthAnchor.constraint(equalToConstant: 300).isActive = true
        stack.addArrangedSubview(row(labelKey: "settings_word_hints", control: wordHintsField))

        // Mic selector
        micPopup.target = self
        micPopup.action = #selector(micChanged)
        micPopup.widthAnchor.constraint(equalToConstant: 300).isActive = true
        stack.addArrangedSubview(row(labelKey: "settings_mic", control: micPopup))

        // Hotkey recorder & mode
        hotKeyButton.target = self
        hotKeyButton.action = #selector(toggleHotKeyCapture)
        hotKeyButton.widthAnchor.constraint(equalToConstant: 140).isActive = true
        hotKeyModePopup.target = self
        hotKeyModePopup.action = #selector(hotKeyModeChanged)
        let hkStack = NSStackView(views: [hotKeyButton, hotKeyModePopup])
        hkStack.orientation = .horizontal
        hkStack.spacing = 10
        stack.addArrangedSubview(row(labelKey: "settings_hotkey", control: hkStack))

        // Auto-paste & Accessibility status
        autoPasteCheckbox.target = self
        autoPasteCheckbox.action = #selector(toggleAutoPaste)
        axButton.target = self
        axButton.action = #selector(openAXSettings)
        let axRow = NSStackView(views: [autoPasteCheckbox, axButton])
        axRow.orientation = .horizontal
        axRow.spacing = 12
        stack.addArrangedSubview(axRow)

        axStatusLabel.font = .systemFont(ofSize: 11)
        axStatusLabel.textColor = .secondaryLabelColor
        axStatusLabel.lineBreakMode = .byWordWrapping
        axStatusLabel.maximumNumberOfLines = 4
        axStatusLabel.preferredMaxLayoutWidth = 470
        stack.addArrangedSubview(axStatusLabel)

        autoSendEnterCheckbox.target = self
        autoSendEnterCheckbox.action = #selector(toggleAutoSendEnter)
        hudKeepVisibleCheckbox.target = self
        hudKeepVisibleCheckbox.action = #selector(toggleHUDKeepVisible)
        let behaviorRow = NSStackView(views: [autoSendEnterCheckbox, hudKeepVisibleCheckbox])
        behaviorRow.orientation = .horizontal
        behaviorRow.spacing = 14
        stack.addArrangedSubview(behaviorRow)

        // Row 167 CustomWords sync button + Row 136 Send Logs button (Share / Telegram / Email)
        wordsButton.target = self
        wordsButton.action = #selector(openCustomWords)
        sendLogButton.target = self
        sendLogButton.action = #selector(showSendLogMenu)
        let footerRow = NSStackView(views: [wordsButton, sendLogButton])
        footerRow.orientation = .horizontal
        footerRow.spacing = 12
        stack.addArrangedSubview(footerRow)

        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "19"
        let verLabel = NSTextField(labelWithString: "\(settings.t("app.name")) v\(version) (Build \(build))")
        verLabel.font = .systemFont(ofSize: 11)
        verLabel.textColor = .tertiaryLabelColor
        stack.addArrangedSubview(verLabel)
    }

    private func row(labelKey: String, control: NSView) -> NSStackView {
        let lbl = NSTextField(labelWithString: settings.t(labelKey))
        lbl.identifier = NSUserInterfaceItemIdentifier(labelKey)
        lbl.alignment = .right
        lbl.widthAnchor.constraint(equalToConstant: 140).isActive = true
        lbl.font = .systemFont(ofSize: 12, weight: .medium)
        let r = NSStackView(views: [lbl, control])
        r.orientation = .horizontal
        r.alignment = .centerY
        r.spacing = 12
        return r
    }

    private func loadValues() {
        serverField.stringValue = settings.serverAddress
        tokenField.stringValue = KeychainHelper.readToken() ?? ""
        tailnetCheckbox.state = settings.requireTailnet ? .on : .off
        wordHintsField.stringValue = settings.wordHints
        autoPasteCheckbox.state = settings.autoPasteEnabled ? .on : .off
        autoSendEnterCheckbox.state = settings.autoSendEnterAfterPaste ? .on : .off
        hudKeepVisibleCheckbox.state = settings.hudKeepVisibleAfterTranscription ? .on : .off
        hotKeyButton.title = settings.hotKeyConfig.displayString
        reloadMics()
        refreshAccessibilityStatus()
        refreshUpdateBanner()
    }

    private func reloadMics() {
        micDevices = AudioRecorderService.listInputDevices()
        micPopup.removeAllItems()
        micPopup.addItem(withTitle: settings.t("mic_system_default"))
        micPopup.lastItem?.representedObject = ""
        for dev in micDevices {
            micPopup.addItem(withTitle: dev.name)
            micPopup.lastItem?.representedObject = dev.uid
        }
        if let idx = micPopup.itemArray.firstIndex(where: { ($0.representedObject as? String) == settings.selectedMicUID }) {
            micPopup.selectItem(at: idx)
        } else {
            micPopup.selectItem(at: 0)
        }
    }

    private func refreshLocalizedStrings() {
        window?.title = "\(settings.t("app.name")) · \(settings.t("settings_title"))"
        tailnetCheckbox.title = settings.t("settings_require_tailnet")
        autoPasteCheckbox.title = settings.t("settings_auto_paste")
        autoSendEnterCheckbox.title = settings.t("settings_auto_send_enter")
        hudKeepVisibleCheckbox.title = settings.t("settings_hud_keep_visible")
        axButton.title = settings.t(AutoPasteService.openSettingsTitleKey)
        testConnButton.title = settings.t("settings_test_connection")
        wordsButton.title = settings.t("settings_manage_words")
        sendLogButton.title = settings.t("menu.send_logs")

        formatPopup.removeAllItems()
        for f in AudioFormatOption.allCases {
            formatPopup.addItem(withTitle: settings.t(f.localizationKey))
            formatPopup.lastItem?.representedObject = f.rawValue
        }
        if let idx = formatPopup.itemArray.firstIndex(where: { ($0.representedObject as? String) == settings.audioFormat.rawValue }) {
            formatPopup.selectItem(at: idx)
        }

        languagePopup.removeAllItems()
        for l in AppLanguage.allCases {
            languagePopup.addItem(withTitle: settings.t(l.localizationKey))
            languagePopup.lastItem?.representedObject = l.rawValue
        }
        if let idx = languagePopup.itemArray.firstIndex(where: { ($0.representedObject as? String) == settings.selectedLanguage.rawValue }) {
            languagePopup.selectItem(at: idx)
        }

        hotKeyModePopup.removeAllItems()
        hotKeyModePopup.addItem(withTitle: settings.t("hotkey_mode_toggle"))
        hotKeyModePopup.lastItem?.representedObject = HotKeyMode.toggle.rawValue
        hotKeyModePopup.addItem(withTitle: settings.t("hotkey_mode_ptt"))
        hotKeyModePopup.lastItem?.representedObject = HotKeyMode.pushToTalk.rawValue
        if let idx = hotKeyModePopup.itemArray.firstIndex(where: { ($0.representedObject as? String) == settings.hotKeyMode.rawValue }) {
            hotKeyModePopup.selectItem(at: idx)
        }

        if let idx = modelPopup.itemArray.firstIndex(where: { ($0.representedObject as? String) == settings.selectedModel.rawValue }) {
            modelPopup.selectItem(at: idx)
        }

        // Update row labels
        if let content = window?.contentView {
            updateLabels(in: content)
        }
        refreshAccessibilityStatus()
        refreshUpdateBanner()
    }

    private func updateLabels(in view: NSView) {
        for sub in view.subviews {
            if let lbl = sub as? NSTextField, let id = lbl.identifier?.rawValue, id.hasPrefix("settings_") {
                lbl.stringValue = settings.t(id)
            }
            updateLabels(in: sub)
        }
    }

    func refreshAccessibilityStatusFromObserver() {
        refreshAccessibilityStatus()
    }

    private func refreshAccessibilityStatus() {
        let trusted = AutoPasteService.isAccessibilityTrusted
        axStatusLabel.stringValue = trusted
            ? settings.t("ax_status_granted")
            : settings.t(AutoPasteService.missingStatusKey)
    }

    private func refreshUpdateBanner() {
        if let decision = UpdateChecker.shared.activeDecision {
            updateBanner.isHidden = false
            updateBannerLabel.stringValue = decision.title(korean: settings.isKorean)
        } else {
            updateBanner.isHidden = true
        }
    }

    @objc private func handleUpdateChanged() {
        refreshUpdateBanner()
    }

    @objc private func handleLanguageChanged() {
        refreshLocalizedStrings()
    }

    @objc private func dismissUpdateBanner() {
        UpdateChecker.shared.dismissCurrentNotice()
    }

    @objc private func saveServerSettings() {
        settings.serverAddress = serverField.stringValue
    }

    @objc private func saveToken() {
        KeychainHelper.saveToken(tokenField.stringValue)
    }

    @objc private func saveWordHints() {
        settings.wordHints = wordHintsField.stringValue
    }

    @objc private func toggleTailnet() {
        settings.requireTailnet = (tailnetCheckbox.state == .on)
    }

    @objc private func modelChanged() {
        if let raw = modelPopup.selectedItem?.representedObject as? String,
           let model = TranscriptionModel(rawValue: raw) {
            settings.selectedModel = model
        }
    }

    @objc private func formatChanged() {
        if let raw = formatPopup.selectedItem?.representedObject as? String,
           let fmt = AudioFormatOption(rawValue: raw) {
            settings.audioFormat = fmt
        }
    }

    @objc private func languageChanged() {
        if let raw = languagePopup.selectedItem?.representedObject as? String,
           let lang = AppLanguage(rawValue: raw) {
            settings.selectedLanguage = lang
        }
    }

    @objc private func micChanged() {
        if let uid = micPopup.selectedItem?.representedObject as? String {
            settings.selectedMicUID = uid
        }
    }

    @objc private func hotKeyModeChanged() {
        if let raw = hotKeyModePopup.selectedItem?.representedObject as? String,
           let mode = HotKeyMode(rawValue: raw) {
            settings.hotKeyMode = mode
        }
    }

    @objc private func toggleAutoPaste() {
        let enabled = (autoPasteCheckbox.state == .on)
        settings.autoPasteEnabled = enabled
        if enabled && !AutoPasteService.isAccessibilityTrusted {
            AutoPasteService.requestAccessibilityAccess()
        }
        refreshAccessibilityStatus()
    }

    @objc private func toggleAutoSendEnter() {
        settings.autoSendEnterAfterPaste = (autoSendEnterCheckbox.state == .on)
    }

    @objc private func toggleHUDKeepVisible() {
        settings.hudKeepVisibleAfterTranscription = (hudKeepVisibleCheckbox.state == .on)
    }

    @objc private func openAXSettings() {
        if !AutoPasteService.isAccessibilityTrusted {
            AutoPasteService.requestAccessibilityAccess()
        }
        AutoPasteService.openAccessibilitySettings()
        refreshAccessibilityStatus()
    }

    @objc private func handleTestConnection() {
        saveServerSettings()
        saveToken()
        testStatusLabel.stringValue = settings.t("conn_testing")
        let validation = settings.serverURLValidation
        let config = settings.apiConfig
        let token = KeychainHelper.readToken()
        let lang = settings.selectedLanguage
        Task {
            do {
                try await TranscriptionClient.shared.testConnection(
                    validation: validation,
                    config: config,
                    bearerToken: token
                )
                await MainActor.run {
                    self.testStatusLabel.stringValue = L10n.string("conn_ok", language: lang)
                }
            } catch let err as TranscriptionError {
                await MainActor.run {
                    self.testStatusLabel.stringValue = err.localizedMessage(language: lang)
                }
            } catch {
                await MainActor.run {
                    self.testStatusLabel.stringValue = error.localizedDescription
                }
            }
        }
    }

    @objc private func toggleHotKeyCapture() {
        if isCapturingHotKey {
            stopHotKeyCapture()
            return
        }
        isCapturingHotKey = true
        hotKeyButton.title = settings.t("hotkey_press_prompt")
        localKeyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self else { return event }
            if event.keyCode == UInt16(kVK_Escape) {
                self.stopHotKeyCapture()
                return nil
            }
            var carbonMods: UInt32 = 0
            let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            if flags.contains(.control) { carbonMods |= UInt32(controlKey) }
            if flags.contains(.option) { carbonMods |= UInt32(optionKey) }
            if flags.contains(.shift) { carbonMods |= UInt32(shiftKey) }
            if flags.contains(.command) { carbonMods |= UInt32(cmdKey) }
            if carbonMods != 0 {
                self.settings.hotKeyConfig = HotKeyConfig(keyCode: UInt32(event.keyCode), carbonModifiers: carbonMods)
                self.stopHotKeyCapture()
                return nil
            }
            return nil
        }
    }

    private func stopHotKeyCapture() {
        isCapturingHotKey = false
        if let monitor = localKeyMonitor {
            NSEvent.removeMonitor(monitor)
            localKeyMonitor = nil
        }
        hotKeyButton.title = settings.hotKeyConfig.displayString
    }

    @objc private func showSendLogMenu() {
        let menu = NSMenu()
        let shareItem = NSMenuItem(title: settings.t("log_share"), action: #selector(logShare), keyEquivalent: "")
        shareItem.target = self
        menu.addItem(shareItem)

        let tgItem = NSMenuItem(title: settings.t("log_telegram"), action: #selector(logTelegram), keyEquivalent: "")
        tgItem.target = self
        menu.addItem(tgItem)

        let mailItem = NSMenuItem(title: settings.t("log_email"), action: #selector(logEmail), keyEquivalent: "")
        mailItem.target = self
        menu.addItem(mailItem)

        let copyItem = NSMenuItem(title: settings.t("log_copy_text"), action: #selector(logCopyText), keyEquivalent: "")
        copyItem.target = self
        menu.addItem(copyItem)

        let pt = NSPoint(x: 0, y: sendLogButton.bounds.height + 4)
        menu.popUp(positioning: nil, at: pt, in: sendLogButton)
    }

    @objc private func logShare() {
        LogExportHelper.shareLog(relativeTo: sendLogButton, settings: settings)
    }

    @objc private func logTelegram() {
        LogExportHelper.sendViaTelegram(settings: settings)
    }

    @objc private func logEmail() {
        LogExportHelper.sendViaEmail(settings: settings)
    }

    @objc private func openCustomWords() {
        if customWordsController == nil {
            customWordsController = CustomWordsWindowController()
        }
        customWordsController?.showAndRefresh()
    }

    @objc private func logCopyText() {
        LogExportHelper.copyLogText(settings: settings)
    }
}
