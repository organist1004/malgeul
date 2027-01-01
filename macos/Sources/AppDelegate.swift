import AppKit

final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private enum CaptureState {
        case idle
        case requestingPermission
        case recording
        case processing
    }

    private struct PendingDelivery {
        let text: String
        let autoPasteEnabled: Bool
        let autoSendEnter: Bool
    }

    private let settings = AppSettings.shared
    private let history = HistoryStore.shared
    private let recorder = AudioRecorderService()
    private let hud = FloatingHUDPanel()
    private var settingsController: SettingsWindowController?
    private var customWordsController: CustomWordsWindowController?
    private var statusItem: NSStatusItem?
    private weak var activeStatusMenu: NSMenu?
    private var isStatusMenuOpen = false
    private var pendingDelivery: PendingDelivery?
    private var recordTimer: Timer?
    private var recordStartDate: Date?
    private var processingAnimTimer: Timer?
    private var processingAnimPhase: Int = 0
    private var captureState: CaptureState = .idle
    private var pendingStopAfterPermission = false
    private var didShowAccessibilityNotice = false

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        history.recoverOnStartup(language: settings.selectedLanguage)

        setupStatusItem()
        bindHotKey()
        // Refresh idle icon once after the initial launch runloop completes
        DispatchQueue.main.async { [weak self] in
            guard let self, self.captureState == .idle else { return }
            self.updateStatusIcon(state: .idle)
        }
        hud.onCapsuleClick = { [weak self] in
            guard let self else { return }
            switch self.captureState {
            case .recording:
                DiagnosticsLogStore.shared.record(category: "hud", event: "click_stop")
                self.stopAndTranscribe()
            case .idle:
                if self.recorder.isRecording {
                    DiagnosticsLogStore.shared.record(category: "hud", event: "click_stop_recovered")
                    self.stopAndTranscribe()
                } else {
                    self.hud.cancelAutoHide()
                    DiagnosticsLogStore.shared.record(category: "hud", event: "click_start")
                    self.startRecording()
                }
            case .requestingPermission:
                DiagnosticsLogStore.shared.record(category: "hud", event: "click_ignored_permission")
            case .processing:
                DiagnosticsLogStore.shared.record(category: "hud", event: "click_ignored_processing")
            }
        }
        rebuildMenu()

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleLanguageChanged),
            name: .malgeulLanguageChanged,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleHotKeyChanged),
            name: .malgeulHotKeyChanged,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleUpdateChanged),
            name: .malgeulUpdateChanged,
            object: nil
        )

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleApplicationDidBecomeActive),
            name: NSApplication.didBecomeActiveNotification,
            object: nil
        )

        UpdateChecker.shared.checkOnLaunchIfDue()
        DiagnosticsLogStore.shared.record(category: "app", event: "macos_launch v1.0.0")

        if settings.autoPasteEnabled && !AutoPasteService.isAccessibilityTrusted {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self] in
                guard let self, self.settings.autoPasteEnabled, !AutoPasteService.isAccessibilityTrusted else { return }
                self.presentAccessibilityOnboarding()
            }
        }
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if NSApp.modalWindow != nil {
            NSApp.abortModal()
        }
        GlobalHotKeyManager.shared.unregister()
        recordTimer?.invalidate()
        recordTimer = nil
        stopProcessingAnimation()
        recorder.cancelRecording()
        hud.hideNow()
        return .terminateNow
    }

    func applicationWillTerminate(_ notification: Notification) {
        GlobalHotKeyManager.shared.unregister()
        recordTimer?.invalidate()
        recordTimer = nil
        recorder.cancelRecording()
        hud.hideNow()
    }

    private func setupStatusItem() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        // Assign statusItem BEFORE calling updateStatusIcon so statusItem?.button is non-nil on launch.
        statusItem = item
        if let button = item.button {
            button.imagePosition = .imageOnly
            button.imageScaling = .scaleProportionallyDown
            button.contentTintColor = nil
            button.target = self
            button.action = #selector(handleStatusItemClick(_:))
            // Row 166 #1: trigger right-click on .rightMouseDown so the very first right-click
            // opens the native status item menu reliably even when the app is inactive.
            button.sendAction(on: [.leftMouseUp, .rightMouseDown])
            applyStatusIcon(to: button, state: .idle)
            updateStatusToolTip()
        }
    }

    private func updateStatusToolTip() {
        statusItem?.button?.toolTip = settings.tf("status_tooltip", settings.hotKeyConfig.displayString)
    }

    @objc private func handleStatusItemClick(_ sender: NSStatusBarButton) {
        let event = NSApp.currentEvent
        let isRightClick = (event?.type == .rightMouseDown || event?.type == .rightMouseUp || event?.buttonNumber == 1)
        let isOptionOrControl = event?.modifierFlags.contains(.option) == true || event?.modifierFlags.contains(.control) == true
        if isRightClick || isOptionOrControl {
            DiagnosticsLogStore.shared.record(category: "menubar", event: "right_click_menu type=\(event?.type.rawValue ?? 0)")
            showStatusItemMenu(from: sender)
        } else {
            DiagnosticsLogStore.shared.record(category: "menubar", event: "left_click_toggle")
            toggleRecording()
        }
    }

    private func showStatusItemMenu(from sender: NSStatusBarButton) {
        guard let item = statusItem else { return }
        let menu = buildMenu()
        menu.delegate = self
        activeStatusMenu = menu
        isStatusMenuOpen = true
        item.menu = menu
        sender.performClick(nil)
    }

    func menuWillOpen(_ menu: NSMenu) {
        if menu === activeStatusMenu {
            isStatusMenuOpen = true
        }
    }

    func menuDidClose(_ menu: NSMenu) {
        if menu === activeStatusMenu {
            statusItem?.menu = nil
            activeStatusMenu = nil
            isStatusMenuOpen = false
            flushPendingDeliveryIfNeeded()
        }
    }

    private func bindHotKey() {
        let manager = GlobalHotKeyManager.shared
        manager.onKeyDown = { [weak self] in
            guard let self else { return }
            DiagnosticsLogStore.shared.record(
                category: "hotkey",
                event: "toggle_dispatch state=\(self.captureState) mode=\(self.settings.hotKeyMode.rawValue)"
            )
            switch self.settings.hotKeyMode {
            case .toggle:
                self.toggleRecording()
            case .pushToTalk:
                if self.captureState == .idle {
                    self.startRecording()
                }
            }
        }
        manager.onKeyUp = { [weak self] in
            guard let self else { return }
            if self.settings.hotKeyMode == .pushToTalk {
                if self.captureState == .recording || self.recorder.isRecording {
                    self.stopAndTranscribe()
                } else if self.captureState == .requestingPermission {
                    self.pendingStopAfterPermission = true
                }
            }
        }
        manager.register(config: settings.hotKeyConfig)
    }

    @objc private func handleLanguageChanged() {
        let tip = settings.t("menubar.tooltip")
        statusItem?.button?.toolTip = tip
        statusItem?.button?.setAccessibilityLabel(tip)
        updateStatusToolTip()
        rebuildMenu()
    }

    @objc private func handleHotKeyChanged() {
        GlobalHotKeyManager.shared.register(config: settings.hotKeyConfig)
        updateStatusToolTip()
        rebuildMenu()
    }

    @objc private func handleUpdateChanged() {
        rebuildMenu()
    }

    private func rebuildMenu() {
        // Menu is built dynamically on right-click / Option-click so left-click toggles recording directly.
    }

    private func buildMenu() -> NSMenu {
        let menu = NSMenu()

        let appVersion = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let versionHeaderItem = NSMenuItem(
            title: settings.tf("menu.version_header", settings.t("app.name"), appVersion),
            action: nil,
            keyEquivalent: ""
        )
        versionHeaderItem.isEnabled = false
        menu.addItem(versionHeaderItem)
        menu.addItem(.separator())

        if let decision = UpdateChecker.shared.activeDecision {
            let noticeItem = NSMenuItem(
                title: "★ \(decision.title(korean: settings.isKorean))",
                action: #selector(openSettings),
                keyEquivalent: ""
            )
            noticeItem.target = self
            menu.addItem(noticeItem)
            menu.addItem(.separator())
        }

        let isRec = (captureState == .recording || recorder.isRecording)
        let recTitle = isRec
            ? settings.t("menu.stop_recording")
            : settings.tf("menu.start_recording", settings.hotKeyConfig.displayString)
        let recItem = NSMenuItem(title: recTitle, action: #selector(toggleRecording), keyEquivalent: "")
        recItem.target = self
        menu.addItem(recItem)

        if hud.isVisible {
            let hideItem = NSMenuItem(
                title: settings.t("menu.hide_capsule"),
                action: #selector(hideHUDFromMenu),
                keyEquivalent: ""
            )
            hideItem.target = self
            menu.addItem(hideItem)
        }

        if history.latestFailedWithAudio != nil {
            let retryItem = NSMenuItem(title: settings.t("menu.retry_failed"), action: #selector(retryLatestFailed), keyEquivalent: "")
            retryItem.target = self
            menu.addItem(retryItem)
        }

        menu.addItem(.separator())

        let historyHeader = NSMenuItem(title: settings.t("menu.recent_history"), action: nil, keyEquivalent: "")
        historyHeader.isEnabled = false
        menu.addItem(historyHeader)

        let recent = history.records.filter { $0.status == .completed && !$0.isDiscarded && !$0.text.isEmpty }.prefix(5)
        if recent.isEmpty {
            let emptyItem = NSMenuItem(title: settings.t("menu.no_history"), action: nil, keyEquivalent: "")
            emptyItem.isEnabled = false
            menu.addItem(emptyItem)
        } else {
            for rec in recent {
                let singleLine = rec.text.replacingOccurrences(of: "\n", with: " ")
                let clipped = singleLine.count > 40 ? String(singleLine.prefix(40)) + "…" : singleLine
                let item = NSMenuItem(title: clipped, action: #selector(copyHistoryItem(_:)), keyEquivalent: "")
                item.target = self
                item.representedObject = rec.text
                menu.addItem(item)
            }
        }

        menu.addItem(.separator())

        let wordsItem = NSMenuItem(title: settings.t("menu.words"), action: #selector(openCustomWords), keyEquivalent: "")
        wordsItem.target = self
        menu.addItem(wordsItem)

        let settingsItem = NSMenuItem(title: settings.t("menu.settings"), action: #selector(openSettings), keyEquivalent: ",")
        settingsItem.target = self
        menu.addItem(settingsItem)

        if !AutoPasteService.isAccessibilityTrusted {
            let axItem = NSMenuItem(
                title: settings.t("menu.request_ax_permission"),
                action: #selector(requestAccessibilityPermission),
                keyEquivalent: ""
            )
            axItem.target = self
            menu.addItem(axItem)
        }

        let logMenu = NSMenu()
        let shareItem = NSMenuItem(title: settings.t("log_share"), action: #selector(sendLogShare), keyEquivalent: "")
        shareItem.target = self
        logMenu.addItem(shareItem)
        let tgItem = NSMenuItem(title: settings.t("log_telegram"), action: #selector(sendLogTelegram), keyEquivalent: "")
        tgItem.target = self
        logMenu.addItem(tgItem)
        let mailItem = NSMenuItem(title: settings.t("log_email"), action: #selector(sendLogEmail), keyEquivalent: "")
        mailItem.target = self
        logMenu.addItem(mailItem)
        let copyLogItem = NSMenuItem(title: settings.t("log_copy_text"), action: #selector(copyLogText), keyEquivalent: "")
        copyLogItem.target = self
        logMenu.addItem(copyLogItem)

        let logParent = NSMenuItem(title: settings.t("menu.send_logs"), action: nil, keyEquivalent: "")
        logParent.submenu = logMenu
        menu.addItem(logParent)

        menu.addItem(.separator())

        let quitItem = NSMenuItem(title: settings.t("menu.quit"), action: #selector(quitApp), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)

        return menu
    }

    @objc private func toggleRecording() {
        switch captureState {
        case .recording:
            stopAndTranscribe()
        case .idle:
            if recorder.isRecording {
                stopAndTranscribe()
            } else {
                startRecording()
            }
        case .requestingPermission:
            pendingStopAfterPermission = true
        case .processing:
            DiagnosticsLogStore.shared.record(category: "hotkey", event: "toggle_ignored_processing")
        }
    }

    private func startRecording() {
        pendingStopAfterPermission = false
        let preStatus = AudioRecorderService.currentAuthorizationStatus()
        // Row 166 #4: when microphone access is already granted, start synchronously on the main
        // thread so clicking the idle HUD capsule immediately transitions to .recording without
        // leaving a race window for auto-hide or pendingStopAfterPermission.
        if preStatus == .authorized {
            beginRecordingSession()
            return
        }

        captureState = .requestingPermission
        if preStatus == .notDetermined {
            NSApp.activate(ignoringOtherApps: true)
        }
        AudioRecorderService.requestPermission { [weak self] granted in
            guard let self else { return }
            guard granted else {
                self.captureState = .idle
                self.updateStatusIcon(state: .permissionDenied)
                self.hud.show(state: .error(self.settings.t("err_mic_permission")), settings: self.settings)
                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone") {
                    DiagnosticsLogStore.shared.record(category: "mic", event: "permission_prompt_settings_available")
                    if preStatus == .denied || preStatus == .restricted {
                        LogExportHelper.showNotice(
                            title: self.settings.t("err_mic_permission"),
                            body: self.settings.t("mic_permission_guide"),
                            settings: self.settings,
                            actionTitle: self.settings.t("settings_open_mic"),
                            actionURL: url,
                            autoCloseAfter: nil
                        )
                    }
                }
                self.rebuildMenu()
                return
            }
            if self.pendingStopAfterPermission {
                self.pendingStopAfterPermission = false
                self.captureState = .idle
                self.hud.hideNow()
                self.rebuildMenu()
                return
            }
            self.beginRecordingSession()
        }
    }

    private func beginRecordingSession() {
        hud.cancelAutoHide()
        let fmt = settings.audioFormat
        let id = UUID()
        let filename = "\(id.uuidString).\(fmt.fileExtension)"
        let url = history.audioDirectory.appendingPathComponent(filename)
        do {
            try recorder.startRecording(format: fmt, outputURL: url, preferredMicUID: settings.selectedMicUID)
            captureState = .recording
            recordStartDate = Date()
            updateStatusIcon(state: .recording)
            hud.show(state: .recording(elapsed: 0, level: 0), settings: settings)
            recordTimer?.invalidate()
            let timer = Timer(timeInterval: 0.08, repeats: true) { [weak self] _ in
                guard let self, self.captureState == .recording, let start = self.recordStartDate else { return }
                let level = self.recorder.currentNormalizedLevel()
                self.hud.updateRecording(elapsed: Date().timeIntervalSince(start), level: level, settings: self.settings)
            }
            RunLoop.main.add(timer, forMode: .common)
            recordTimer = timer
            rebuildMenu()
        } catch {
            captureState = .idle
            hud.show(state: .error(settings.t("err_record_start")), settings: settings)
            DiagnosticsLogStore.shared.record(category: "audio", event: "start_failed err=\(error.localizedDescription)")
            rebuildMenu()
        }
    }

    private func stopAndTranscribe() {
        recordTimer?.invalidate()
        recordTimer = nil
        recordStartDate = nil
        updateStatusIcon(state: .idle)

        guard let result = recorder.stopRecording() else {
            captureState = .idle
            hud.hideNow()
            rebuildMenu()
            return
        }

        let silenceCheck = AudioSilenceDetector.analyze(url: result.url, fallbackDuration: result.duration)
        if silenceCheck.isSilent {
            try? FileManager.default.removeItem(at: result.url)
            DiagnosticsLogStore.shared.record(
                category: "record",
                event: String(
                    format: "silence_skipped duration=%.2f rms=%.1f peak=%.4f active_ratio=%.3f reason=%@",
                    silenceCheck.durationSeconds,
                    silenceCheck.rmsDBFS,
                    silenceCheck.peakAmplitude,
                    silenceCheck.activeFrameRatio,
                    silenceCheck.reason
                )
            )
            captureState = .idle
            hud.show(state: .silent, settings: settings)
            rebuildMenu()
            return
        } else {
            DiagnosticsLogStore.shared.record(
                category: "record",
                event: String(
                    format: "silence_passed duration=%.2f rms=%.1f peak=%.4f active_ratio=%.3f",
                    silenceCheck.durationSeconds,
                    silenceCheck.rmsDBFS,
                    silenceCheck.peakAmplitude,
                    silenceCheck.activeFrameRatio
                )
            )
        }

        let record = TranscriptionRecord(
            id: UUID(),
            createdAt: Date(),
            durationSeconds: result.duration,
            modelRawValue: settings.selectedModel.rawValue,
            languageRawValue: settings.selectedLanguage.rawValue,
            text: "",
            status: .uploading,
            errorMessage: nil,
            audioFilename: result.url.lastPathComponent,
            audioFormatRawValue: settings.audioFormat.rawValue,
            wordHints: settings.wordHints
        )
        history.add(record)
        transcribe(record: record, audioURL: result.url)
    }

    @objc private func retryLatestFailed() {
        guard captureState == .idle,
              let rec = history.latestFailedWithAudio,
              let url = history.audioURL(for: rec) else {
            return
        }
        transcribe(record: rec, audioURL: url)
    }

    private func transcribe(record: TranscriptionRecord, audioURL: URL) {
        captureState = .processing
        updateStatusIcon(state: .processing)
        hud.show(state: .processing, settings: settings)
        rebuildMenu()

        let validation = settings.serverURLValidation
        let requireTailnet = settings.requireTailnet
        let config = settings.apiConfig
        let model = record.model
        let lang = settings.selectedLanguage
        let token = KeychainHelper.readToken()
        let hints = record.wordHints

        let baseURL: URL
        switch validation {
        case .ok(let validURL):
            baseURL = validURL
        case .rejected(let problem):
            DiagnosticsLogStore.shared.record(
                category: "transcribe",
                event: "validation_failed reason=\(problem)"
            )
            var updated = record
            updated.status = .failed
            updated.errorMessage = problem.localizedMessage(language: lang)
            history.update(updated)
            hud.show(state: .error(updated.errorMessage ?? settings.t("err_generic")), settings: settings)
            captureState = .idle
            updateStatusIcon(state: .idle)
            rebuildMenu()
            return
        }

        Task {
            do {
                let text = try await TranscriptionClient.shared.transcribe(
                    audioURL: audioURL,
                    audioFormat: record.audioFormat,
                    durationSeconds: record.durationSeconds,
                    baseURL: baseURL,
                    requireTailnet: requireTailnet,
                    config: config,
                    model: model,
                    language: lang,
                    wordHints: hints,
                    bearerToken: token,
                    onProgress: { _ in }
                )
                await MainActor.run {
                    var updated = record
                    updated.text = text
                    updated.status = .completed
                    updated.errorMessage = nil
                    if !self.settings.saveHistoryLocally {
                        updated.discarded = true
                    }
                    self.history.update(updated)
                    self.history.deleteAudio(for: updated)
                    // Row 166 #2: if the status item menu is currently open/tracking, copy safely
                    // right away and defer synthetic Cmd+V / Enter until menuDidClose returns focus.
                    if self.isStatusMenuOpen {
                        AutoPasteService.copyOnly(text)
                        self.pendingDelivery = PendingDelivery(
                            text: text,
                            autoPasteEnabled: self.settings.autoPasteEnabled,
                            autoSendEnter: self.settings.autoSendEnterAfterPaste
                        )
                        DiagnosticsLogStore.shared.record(category: "paste", event: "deferred_while_menu_open")
                        self.hud.show(state: .copied, settings: self.settings)
                    } else {
                        self.deliverAndUpdateHUD(
                            text: text,
                            autoPasteEnabled: self.settings.autoPasteEnabled,
                            autoSendEnter: self.settings.autoSendEnterAfterPaste
                        )
                    }
                    self.captureState = .idle
                    self.updateStatusIcon(state: .idle)
                    self.rebuildMenu()
                }
            } catch let err as TranscriptionError {
                await MainActor.run {
                    if case .noSpeechDetected = err {
                        self.history.deleteAudio(for: record)
                        var discarded = record
                        discarded.status = .completed
                        discarded.discarded = true
                        discarded.errorMessage = nil
                        self.history.update(discarded)
                        self.hud.show(state: .silent, settings: self.settings)
                    } else {
                        var updated = record
                        updated.status = .failed
                        updated.errorMessage = err.localizedMessage(language: lang)
                        self.history.update(updated)
                        self.hud.show(state: .error(updated.errorMessage ?? self.settings.t("err_generic")), settings: self.settings)
                    }
                    self.captureState = .idle
                    self.updateStatusIcon(state: .idle)
                    self.rebuildMenu()
                }
            } catch {
                await MainActor.run {
                    var updated = record
                    updated.status = .failed
                    updated.errorMessage = error.localizedDescription
                    self.history.update(updated)
                    self.hud.show(state: .error(error.localizedDescription), settings: self.settings)
                    self.captureState = .idle
                    self.updateStatusIcon(state: .idle)
                    self.rebuildMenu()
                }
            }
        }
    }

    private enum MenuBarIconState {
        case idle
        case recording
        case processing
        case permissionDenied
    }

    private func updateStatusIcon(state: MenuBarIconState) {
        guard let button = statusItem?.button else { return }
        applyStatusIcon(to: button, state: state)
    }

    private func applyStatusIcon(to button: NSStatusBarButton, state: MenuBarIconState) {
        let img: NSImage
        switch state {
        case .idle:
            stopProcessingAnimation()
            img = makeIdleMenuBarIcon()
        case .recording:
            stopProcessingAnimation()
            img = makeRecordingMenuBarIcon()
        case .processing:
            img = makeProcessingMenuBarIcon(phase: processingAnimPhase)
            startProcessingAnimation()
        case .permissionDenied:
            stopProcessingAnimation()
            if let symbol = NSImage(systemSymbolName: "mic.slash", accessibilityDescription: settings.t("app.name")) {
                symbol.isTemplate = true
                img = symbol
            } else {
                img = makeIdleMenuBarIcon()
            }
        }
        let tip = settings.t("menubar.tooltip")
        button.toolTip = tip
        button.setAccessibilityLabel(tip)
        button.imagePosition = .imageOnly
        button.imageScaling = .scaleProportionallyDown
        button.contentTintColor = nil
        button.image = img
        button.needsDisplay = true
    }

    private func startProcessingAnimation() {
        guard processingAnimTimer == nil else { return }
        processingAnimPhase = 0
        let timer = Timer(timeInterval: 0.10, repeats: true) { [weak self] _ in
            guard let self else { return }
            guard self.captureState == .processing else {
                self.stopProcessingAnimation()
                return
            }
            self.processingAnimPhase &+= 1
            self.statusItem?.button?.image = self.makeProcessingMenuBarIcon(phase: self.processingAnimPhase)
        }
        RunLoop.main.add(timer, forMode: .common)
        processingAnimTimer = timer
    }

    private func stopProcessingAnimation() {
        processingAnimTimer?.invalidate()
        processingAnimTimer = nil
        processingAnimPhase = 0
    }

    /// Colorful non-template menu bar icon (18x18pt) matching Malgeul's app icon motif:
    /// Brand Lavender/indigo-to-teal gradient waveform bars on the left + 3 horizontal text lines on the right.
    private func makeIdleMenuBarIcon() -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let img = NSImage(size: size, flipped: false) { _ in
            // Left: 5 vertical rounded waveform bars (indigo/lavender -> teal gradient)
            let barColors: [NSColor] = [
                NSColor(red: 0x72/255.0, green: 0x5B/255.0, blue: 0xC4/255.0, alpha: 1.0),
                NSColor(red: 0x5B/255.0, green: 0x67/255.0, blue: 0xC9/255.0, alpha: 1.0),
                NSColor(red: 0x3F/255.0, green: 0x7E/255.0, blue: 0xC5/255.0, alpha: 1.0),
                NSColor(red: 0x2B/255.0, green: 0x9E/255.0, blue: 0xB5/255.0, alpha: 1.0),
                NSColor(red: 0x26/255.0, green: 0xC6/255.0, blue: 0xBA/255.0, alpha: 1.0)
            ]
            let barWidth: CGFloat = 1.4
            let barSpacing: CGFloat = 0.72
            let barHeights: [CGFloat] = [4.4, 8.4, 12.8, 8.4, 4.4]
            let startX: CGFloat = 1.0
            let midY: CGFloat = 9.0
            for (idx, h) in barHeights.enumerated() {
                barColors[idx].setFill()
                let x = startX + CGFloat(idx) * (barWidth + barSpacing)
                let rect = NSRect(x: x, y: midY - h / 2.0, width: barWidth, height: h)
                NSBezierPath(roundedRect: rect, xRadius: barWidth / 2.0, yRadius: barWidth / 2.0).fill()
            }

            // Right: 3 horizontal rounded text lines (matching indigo->teal accent)
            let lineHeight: CGFloat = 1.5
            let lineX: CGFloat = 12.0
            let lines: [(y: CGFloat, w: CGFloat, color: NSColor)] = [
                (11.35, 4.6, NSColor(red: 0x3B/255.0, green: 0x86/255.0, blue: 0xC4/255.0, alpha: 1.0)),
                (8.25, 5.1, NSColor(red: 0x2C/255.0, green: 0xA6/255.0, blue: 0xB5/255.0, alpha: 1.0)),
                (5.15, 3.2, NSColor(red: 0x26/255.0, green: 0xC6/255.0, blue: 0xBA/255.0, alpha: 1.0))
            ]
            for line in lines {
                line.color.setFill()
                let rect = NSRect(x: lineX, y: line.y, width: line.w, height: lineHeight)
                NSBezierPath(roundedRect: rect, xRadius: lineHeight / 2.0, yRadius: lineHeight / 2.0).fill()
            }
            return true
        }
        img.isTemplate = false
        img.accessibilityDescription = settings.t("app.name")
        return img
    }

    /// Non-template circular recording icon (18x18pt) matching Malgeul Android floating button:
    /// indigo circle (#3F51B5), white outer stroke (~1.5pt), teal/cyan mic glyph inside.
    /// Strictly no "R" or "M" text labels.
    private func makeRecordingMenuBarIcon() -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let img = NSImage(size: size, flipped: false) { _ in
            let strokeWidth: CGFloat = 1.5
            let circleRect = NSRect(x: 1.0, y: 1.0, width: 16.0, height: 16.0)
            let circle = NSBezierPath(ovalIn: circleRect)

            // Indigo fill (#3F51B5)
            NSColor(red: 0x3F/255.0, green: 0x51/255.0, blue: 0xB5/255.0, alpha: 1.0).setFill()
            circle.fill()

            // Crisp white outer ring
            NSColor.white.setStroke()
            circle.lineWidth = strokeWidth
            circle.stroke()

            // Teal/cyan microphone glyph (#26C6BA)
            let micColor = NSColor(red: 0x26/255.0, green: 0xC6/255.0, blue: 0xBA/255.0, alpha: 1.0)
            micColor.setFill()
            micColor.setStroke()

            // Mic capsule body
            let capsuleRect = NSRect(x: 7.45, y: 7.6, width: 3.1, height: 5.5)
            NSBezierPath(roundedRect: capsuleRect, xRadius: 1.55, yRadius: 1.55).fill()

            // Mic U-shaped cradle
            let cradle = NSBezierPath()
            cradle.lineWidth = 1.1
            cradle.lineCapStyle = .round
            cradle.appendArc(
                withCenter: NSPoint(x: 9.0, y: 8.8),
                radius: 2.85,
                startAngle: 180,
                endAngle: 360,
                clockwise: false
            )
            cradle.stroke()

            // Stem
            let stem = NSBezierPath()
            stem.lineWidth = 1.1
            stem.lineCapStyle = .round
            stem.move(to: NSPoint(x: 9.0, y: 5.95))
            stem.line(to: NSPoint(x: 9.0, y: 4.55))
            stem.stroke()

            // Base
            let base = NSBezierPath()
            base.lineWidth = 1.1
            base.lineCapStyle = .round
            base.move(to: NSPoint(x: 7.4, y: 4.55))
            base.line(to: NSPoint(x: 10.6, y: 4.55))
            base.stroke()

            return true
        }
        img.isTemplate = false
        img.accessibilityDescription = settings.t("hud_recording")
        return img
    }

    /// Non-template animated circular processing/transcribing icon (18x18pt) matching Malgeul Android:
    /// indigo circle (#3F51B5), white outer stroke (~1.5pt), animated pure white 5-bar waveform inside.
    private func makeProcessingMenuBarIcon(phase: Int) -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let img = NSImage(size: size, flipped: false) { _ in
            let strokeWidth: CGFloat = 1.5
            let circleRect = NSRect(x: 1.0, y: 1.0, width: 16.0, height: 16.0)
            let circle = NSBezierPath(ovalIn: circleRect)

            // Indigo fill (#3F51B5)
            NSColor(red: 0x3F/255.0, green: 0x51/255.0, blue: 0xB5/255.0, alpha: 1.0).setFill()
            circle.fill()

            // Crisp white outer ring
            NSColor.white.setStroke()
            circle.lineWidth = strokeWidth
            circle.stroke()

            // Animated pure white symmetrical 5-bar rounded waveform (taller in center, shorter on edges)
            NSColor.white.setFill()
            let barWidth: CGFloat = 1.3
            let barSpacing: CGFloat = 1.0
            let envelope: [CGFloat] = [0.55, 0.85, 1.0, 0.85, 0.55]
            let phaseOffsets: [CGFloat] = [0.0, 0.85, 1.7, 2.55, 3.4]
            let angle = CGFloat(phase) * 0.55
            let barHeights: [CGFloat] = (0..<5).map { idx in
                let wave = (sin(angle + phaseOffsets[idx]) + 1.0) * 0.5
                let rawHeight = 2.6 + wave * 7.6
                return max(2.4, min(10.6, rawHeight * envelope[idx]))
            }
            let totalWidth = CGFloat(barHeights.count) * barWidth + CGFloat(barHeights.count - 1) * barSpacing
            let startX = (18.0 - totalWidth) / 2.0
            let midY: CGFloat = 9.0
            for (idx, h) in barHeights.enumerated() {
                let x = startX + CGFloat(idx) * (barWidth + barSpacing)
                let rect = NSRect(x: x, y: midY - h / 2.0, width: barWidth, height: h)
                NSBezierPath(roundedRect: rect, xRadius: barWidth / 2.0, yRadius: barWidth / 2.0).fill()
            }
            return true
        }
        img.isTemplate = false
        img.accessibilityDescription = settings.t("hud_processing")
        return img
    }

    @objc private func hideHUDFromMenu() {
        DiagnosticsLogStore.shared.record(category: "hud", event: "menu_hide")
        hud.hideNow()
        rebuildMenu()
    }

    private func deliverAndUpdateHUD(text: String, autoPasteEnabled: Bool, autoSendEnter: Bool) {
        let outcome = AutoPasteService.deliver(text: text, autoPasteEnabled: autoPasteEnabled, autoSendEnter: autoSendEnter)
        if outcome == .copied && autoPasteEnabled && !AutoPasteService.isAccessibilityTrusted {
            let triggered = AutoPasteService.promptAccessibilityIfNeededOnce()
            if triggered || !didShowAccessibilityNotice {
                didShowAccessibilityNotice = true
                LogExportHelper.showNotice(
                    title: settings.t(AutoPasteService.permissionTitleKey),
                    body: settings.t(AutoPasteService.permissionGuideKey),
                    settings: settings,
                    actionTitle: settings.t(AutoPasteService.openSettingsTitleKey),
                    actionURL: AutoPasteService.accessibilitySettingsURL,
                    autoCloseAfter: nil
                )
            }
        }
        hud.show(state: outcome == .inserted ? .inserted : .copied, settings: settings)
    }

    private func flushPendingDeliveryIfNeeded() {
        guard let pending = pendingDelivery else { return }
        pendingDelivery = nil
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { [weak self] in
            guard let self else { return }
            DiagnosticsLogStore.shared.record(
                category: "paste",
                event: "deferred_flushed auto_paste=\(pending.autoPasteEnabled) auto_enter=\(pending.autoSendEnter)"
            )
            self.deliverAndUpdateHUD(
                text: pending.text,
                autoPasteEnabled: pending.autoPasteEnabled,
                autoSendEnter: pending.autoSendEnter
            )
        }
    }

    @objc private func copyHistoryItem(_ sender: NSMenuItem) {
        guard let text = sender.representedObject as? String else { return }
        // User explicitly picked a history item; cancel any deferred auto-paste so clipboard is preserved.
        pendingDelivery = nil
        AutoPasteService.copyOnly(text)
        hud.show(state: .copied, settings: settings)
    }

    private func presentAccessibilityOnboarding() {
        didShowAccessibilityNotice = true
        LogExportHelper.showNotice(
            title: settings.t(AutoPasteService.permissionTitleKey),
            body: settings.t(AutoPasteService.permissionGuideKey),
            settings: settings,
            actionTitle: settings.t(AutoPasteService.openSettingsTitleKey),
            actionURL: AutoPasteService.accessibilitySettingsURL,
            autoCloseAfter: nil
        )
    }

    @objc private func handleApplicationDidBecomeActive() {
        let check = AutoPasteService.refreshAccessibilityTrustOnActivate()
        settingsController?.refreshAccessibilityStatusFromObserver()
        if check.transitionedToTrusted {
            didShowAccessibilityNotice = false
            LogExportHelper.showNotice(
                title: settings.t("ax_ready_title"),
                body: settings.t("ax_already_granted_body"),
                settings: settings,
                actionTitle: nil,
                actionURL: nil,
                autoCloseAfter: 3.5
            )
        }
        rebuildMenu()
    }

    @objc private func requestAccessibilityPermission() {
        let trusted = AutoPasteService.requestAccessibilityAccess()
        if !trusted {
            presentAccessibilityOnboarding()
        } else {
            LogExportHelper.showNotice(
                title: settings.t("ax_ready_title"),
                body: settings.t("ax_already_granted_body"),
                settings: settings,
                actionTitle: nil,
                actionURL: nil,
                autoCloseAfter: 3.5
            )
        }
        rebuildMenu()
    }

    @objc private func openCustomWords() {
        if customWordsController == nil {
            customWordsController = CustomWordsWindowController()
        }
        customWordsController?.showAndRefresh()
    }

    @objc private func openSettings() {
        if settingsController == nil {
            settingsController = SettingsWindowController()
        }
        settingsController?.showAndRefresh()
    }

    @objc private func sendLogShare() {
        LogExportHelper.shareLog(relativeTo: statusItem?.button, settings: settings)
    }

    @objc private func sendLogTelegram() {
        LogExportHelper.sendViaTelegram(settings: settings)
    }

    @objc private func sendLogEmail() {
        LogExportHelper.sendViaEmail(settings: settings)
    }

    @objc private func copyLogText() {
        LogExportHelper.copyLogText(settings: settings)
    }

    @objc private func quitApp() {
        pendingDelivery = nil
        NSApp.terminate(nil)
    }
}
