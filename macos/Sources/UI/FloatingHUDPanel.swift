import AppKit
import QuartzCore

enum HUDState: Equatable {
    case recording(elapsed: TimeInterval, level: CGFloat)
    case processing
    case inserted
    case copied
    case silent
    case error(String)
}

/// 8-bar pill waveform matching Malgeul's iOS `WaveformView` and app icon vertical pill motif.
private final class HUDWaveformBarsView: NSView {
    private var barLayers: [CALayer] = []
    private var samples: [CGFloat] = Array(repeating: 0.14, count: 8)
    private let barWidth: CGFloat = 3.0
    private let barSpacing: CGFloat = 3.0
    private let maxBarHeight: CGFloat = 20.0
    private let minBarHeight: CGFloat = 4.0
    private var pulsePhase: CGFloat = 0

    // Colors echoing Malgeul Brand Lavender v4 + app icon indigo→teal gradient
    private let barColors: [NSColor] = [
        NSColor(red: 0x72/255.0, green: 0x5B/255.0, blue: 0xC4/255.0, alpha: 1.0),
        NSColor(red: 0x6A/255.0, green: 0x65/255.0, blue: 0xC9/255.0, alpha: 1.0),
        NSColor(red: 0x58/255.0, green: 0x78/255.0, blue: 0xC7/255.0, alpha: 1.0),
        NSColor(red: 0x45/255.0, green: 0x8C/255.0, blue: 0xC0/255.0, alpha: 1.0),
        NSColor(red: 0x36/255.0, green: 0x9C/255.0, blue: 0xB5/255.0, alpha: 1.0),
        NSColor(red: 0x2B/255.0, green: 0xA8/255.0, blue: 0xAE/255.0, alpha: 1.0),
        NSColor(red: 0x25/255.0, green: 0xB0/255.0, blue: 0xA9/255.0, alpha: 1.0),
        NSColor(red: 0x21/255.0, green: 0xB5/255.0, blue: 0xA6/255.0, alpha: 1.0)
    ]

    override var intrinsicContentSize: NSSize {
        let width = CGFloat(samples.count) * barWidth + CGFloat(samples.count - 1) * barSpacing
        return NSSize(width: width, height: maxBarHeight)
    }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        for idx in 0..<samples.count {
            let bar = CALayer()
            bar.cornerRadius = barWidth / 2.0
            bar.backgroundColor = barColors[idx].cgColor
            layer?.addSublayer(bar)
            barLayers.append(bar)
        }
        updateFrames()
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layout() {
        super.layout()
        updateFrames()
    }

    func pushLevel(_ level: CGFloat) {
        samples.removeFirst()
        let clamped = max(0.08, min(1.0, level))
        samples.append(clamped)
        updateFrames()
    }

    func setProcessingPulse() {
        pulsePhase += 0.5
        for i in 0..<samples.count {
            let wave = (sin(pulsePhase + CGFloat(i) * 0.65) + 1.0) / 2.0
            samples[i] = 0.22 + wave * 0.52
        }
        updateFrames()
    }

    func setSolidTint(_ color: NSColor, heightFraction: CGFloat) {
        for i in 0..<barLayers.count {
            samples[i] = heightFraction
            barLayers[i].backgroundColor = color.cgColor
        }
        updateFrames()
    }

    func restoreBrandColors() {
        for i in 0..<barLayers.count {
            barLayers[i].backgroundColor = barColors[i].cgColor
        }
    }

    private func updateFrames() {
        let totalHeight = bounds.height > 0 ? bounds.height : maxBarHeight
        CATransaction.begin()
        CATransaction.setAnimationDuration(0.08)
        for (i, bar) in barLayers.enumerated() {
            let h = max(minBarHeight, min(maxBarHeight, samples[i] * maxBarHeight))
            let x = CGFloat(i) * (barWidth + barSpacing)
            let y = (totalHeight - h) / 2.0
            bar.frame = CGRect(x: x, y: y, width: barWidth, height: h)
        }
        CATransaction.commit()
    }
}

/// Non-activating floating capsule HUD (`NSPanel`) styled with Malgeul's Brand Lavender v4
/// identity (`#1C1729` card surface, `#25316F`→`#725BC4` accent border, 8-bar pill waveform).
/// Hidden when idle; shown ONLY when triggered/recording/transcribing/error.
/// Anchored at active monitor bottom-center (`visibleFrame.minY + 32pt`) using AppKit bottom-left origin.
/// Container view forwarding mouse hover enter/exit events via NSTrackingArea.
private final class HUDContainerView: NSView {
    var onHoverChange: ((Bool) -> Void)?
    private var hoverTrackingArea: NSTrackingArea?

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let existing = hoverTrackingArea {
            removeTrackingArea(existing)
        }
        let area = NSTrackingArea(
            rect: bounds,
            options: [.mouseEnteredAndExited, .activeAlways, .inVisibleRect],
            owner: self,
            userInfo: nil
        )
        addTrackingArea(area)
        hoverTrackingArea = area
    }

    override func mouseEntered(with event: NSEvent) {
        onHoverChange?(true)
    }

    override func mouseExited(with event: NSEvent) {
        onHoverChange?(false)
    }
}

final class FloatingHUDPanel: NSPanel, NSGestureRecognizerDelegate {
    private let statusDot = NSView()
    private let waveformView = HUDWaveformBarsView()
    private let label = NSTextField(labelWithString: "")
    private let timeLabel = NSTextField(labelWithString: "")
    private let container = HUDContainerView()
    private let closeButton = NSButton(frame: .zero)
    private let capsuleContextMenu = NSMenu()
    private let hideMenuItem = NSMenuItem(title: "캡슐 숨기기", action: nil, keyEquivalent: "")
    private var isHovered = false
    private var isHoverCloseAllowed = false
    private var autoHideWorkItem: DispatchWorkItem?
    private var showGeneration: Int = 0
    private var currentState: HUDState?
    private var lastFitWidth: CGFloat = 0
    private var processingTimer: Timer?
    var onCapsuleClick: (() -> Void)?
    var onHide: (() -> Void)?
    private let bottomMargin: CGFloat = 32
    private let panelHeight: CGFloat = 46

    // Malgeul Brand Lavender v4 tokens (aligned with iOS BrandTheme.swift)
    private let hudSurface = NSColor(red: 0x1C/255.0, green: 0x17/255.0, blue: 0x29/255.0, alpha: 0.96)
    private let hudBorder = NSColor(red: 0x5F/255.0, green: 0x49/255.0, blue: 0xA6/255.0, alpha: 0.78)
    private let inkColor = NSColor(red: 0xF2/255.0, green: 0xEE/255.0, blue: 0xF9/255.0, alpha: 1.0)
    private let mutedColor = NSColor(red: 0xB9/255.0, green: 0xAB/255.0, blue: 0xEF/255.0, alpha: 1.0)
    private let recordingDotColor = NSColor(red: 0xF9/255.0, green: 0x8A/255.0, blue: 0x82/255.0, alpha: 1.0)
    private let successColor = NSColor(red: 0x5A/255.0, green: 0xD1/255.0, blue: 0x9A/255.0, alpha: 1.0)
    private let warningColor = NSColor(red: 0xF2/255.0, green: 0xC1/255.0, blue: 0x5E/255.0, alpha: 1.0)
    private let errorColor = NSColor(red: 0xF9/255.0, green: 0x8A/255.0, blue: 0x82/255.0, alpha: 1.0)

    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }

    init() {
        let size = NSSize(width: 260, height: 46)
        super.init(
            contentRect: NSRect(origin: .zero, size: size),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        level = .floating
        isOpaque = false
        backgroundColor = .clear
        hasShadow = true
        ignoresMouseEvents = false
        hidesOnDeactivate = false
        // Use .stationary instead of .transient so long recordings never drop the HUD on Space/Mission Control changes.
        collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
        setupUI()
    }

    private func setupUI() {
        container.wantsLayer = true
        container.layer?.backgroundColor = hudSurface.cgColor
        container.layer?.cornerRadius = panelHeight / 2.0
        container.layer?.borderWidth = 1.25
        container.layer?.borderColor = hudBorder.cgColor
        container.translatesAutoresizingMaskIntoConstraints = false
        container.onHoverChange = { [weak self] hovering in
            self?.setHovered(hovering)
        }
        hideMenuItem.target = self
        hideMenuItem.action = #selector(handleContextHideClicked)
        capsuleContextMenu.addItem(hideMenuItem)
        container.menu = capsuleContextMenu

        let click = NSClickGestureRecognizer(target: self, action: #selector(handleCapsuleClicked))
        click.delegate = self
        container.addGestureRecognizer(click)

        statusDot.wantsLayer = true
        statusDot.layer?.cornerRadius = 4.0
        statusDot.translatesAutoresizingMaskIntoConstraints = false

        waveformView.translatesAutoresizingMaskIntoConstraints = false

        label.textColor = inkColor
        label.font = .systemFont(ofSize: 13, weight: .semibold)
        label.alignment = .left
        label.lineBreakMode = .byTruncatingTail
        label.translatesAutoresizingMaskIntoConstraints = false

        timeLabel.textColor = mutedColor
        timeLabel.font = .monospacedDigitSystemFont(ofSize: 12, weight: .medium)
        timeLabel.alignment = .right
        timeLabel.translatesAutoresizingMaskIntoConstraints = false

        guard let content = contentView else { return }
        content.addSubview(container)
        container.addSubview(statusDot)
        container.addSubview(waveformView)
        container.addSubview(label)
        container.addSubview(timeLabel)

        closeButton.wantsLayer = true
        closeButton.isBordered = false
        closeButton.bezelStyle = .regularSquare
        closeButton.title = ""
        closeButton.layer?.backgroundColor = NSColor.white.withAlphaComponent(0.14).cgColor
        closeButton.layer?.cornerRadius = 10.0
        if let sym = NSImage(systemSymbolName: "xmark", accessibilityDescription: nil) {
            let cfg = NSImage.SymbolConfiguration(pointSize: 9.5, weight: .semibold)
            closeButton.image = sym.withSymbolConfiguration(cfg)
            closeButton.contentTintColor = inkColor
        } else {
            closeButton.title = "×"
        }
        closeButton.target = self
        closeButton.action = #selector(handleCloseClicked)
        closeButton.alphaValue = 0.0
        closeButton.isHidden = true
        closeButton.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(closeButton)

        NSLayoutConstraint.activate([
            container.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            container.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            container.topAnchor.constraint(equalTo: content.topAnchor),
            container.bottomAnchor.constraint(equalTo: content.bottomAnchor),

            statusDot.widthAnchor.constraint(equalToConstant: 8),
            statusDot.heightAnchor.constraint(equalToConstant: 8),
            statusDot.leadingAnchor.constraint(equalTo: container.leadingAnchor, constant: 16),
            statusDot.centerYAnchor.constraint(equalTo: container.centerYAnchor),

            waveformView.widthAnchor.constraint(equalToConstant: 45),
            waveformView.heightAnchor.constraint(equalToConstant: 20),
            waveformView.leadingAnchor.constraint(equalTo: statusDot.trailingAnchor, constant: 9),
            waveformView.centerYAnchor.constraint(equalTo: container.centerYAnchor),

            label.leadingAnchor.constraint(equalTo: waveformView.trailingAnchor, constant: 10),
            label.trailingAnchor.constraint(lessThanOrEqualTo: closeButton.leadingAnchor, constant: -6),
            label.centerYAnchor.constraint(equalTo: container.centerYAnchor),

            timeLabel.leadingAnchor.constraint(greaterThanOrEqualTo: label.trailingAnchor, constant: 8),
            timeLabel.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -16),
            timeLabel.centerYAnchor.constraint(equalTo: container.centerYAnchor),

            closeButton.widthAnchor.constraint(equalToConstant: 20),
            closeButton.heightAnchor.constraint(equalToConstant: 20),
            closeButton.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -10),
            closeButton.centerYAnchor.constraint(equalTo: container.centerYAnchor)
        ])
    }

    func show(state: HUDState, settings: AppSettings) {
        showGeneration &+= 1
        let expectedGeneration = showGeneration
        currentState = state
        autoHideWorkItem?.cancel()
        autoHideWorkItem = nil
        stopProcessingAnimation()

        let hideTitle = settings.t("menu.hide_capsule")
        hideMenuItem.title = hideTitle
        closeButton.toolTip = hideTitle
        closeButton.setAccessibilityLabel(hideTitle)

        var hideAfter: TimeInterval? = nil
        var allowHoverClose = true

        switch state {
        case .recording(let elapsed, let level):
            let secs = max(0, Int(elapsed))
            waveformView.restoreBrandColors()
            waveformView.pushLevel(level)
            statusDot.layer?.backgroundColor = recordingDotColor.cgColor
            container.layer?.borderColor = hudBorder.cgColor
            label.stringValue = settings.t("hud_recording")
            timeLabel.stringValue = String(format: "%d:%02d", secs / 60, secs % 60)
            timeLabel.isHidden = false
        case .processing:
            waveformView.restoreBrandColors()
            waveformView.setProcessingPulse()
            startProcessingAnimation()
            statusDot.layer?.backgroundColor = mutedColor.cgColor
            container.layer?.borderColor = hudBorder.cgColor
            label.stringValue = settings.t("hud_processing")
            timeLabel.stringValue = ""
            timeLabel.isHidden = true
            allowHoverClose = false
        case .inserted:
            waveformView.setSolidTint(successColor, heightFraction: 0.45)
            statusDot.layer?.backgroundColor = successColor.cgColor
            container.layer?.borderColor = successColor.withAlphaComponent(0.75).cgColor
            label.stringValue = settings.t("hud_inserted")
            timeLabel.stringValue = ""
            timeLabel.isHidden = true
            hideAfter = settings.hudKeepVisibleAfterTranscription ? nil : 1.6
        case .copied:
            waveformView.setSolidTint(warningColor, heightFraction: 0.45)
            statusDot.layer?.backgroundColor = warningColor.cgColor
            container.layer?.borderColor = warningColor.withAlphaComponent(0.75).cgColor
            label.stringValue = settings.t("hud_copied")
            timeLabel.stringValue = ""
            timeLabel.isHidden = true
            hideAfter = settings.hudKeepVisibleAfterTranscription ? nil : 2.0
        case .silent:
            waveformView.setSolidTint(mutedColor, heightFraction: 0.22)
            statusDot.layer?.backgroundColor = mutedColor.cgColor
            container.layer?.borderColor = hudBorder.cgColor
            label.stringValue = settings.t("hud_no_speech")
            timeLabel.stringValue = ""
            timeLabel.isHidden = true
            hideAfter = 1.6
        case .error(let msg):
            waveformView.setSolidTint(errorColor, heightFraction: 0.35)
            statusDot.layer?.backgroundColor = errorColor.cgColor
            container.layer?.borderColor = errorColor.withAlphaComponent(0.75).cgColor
            label.stringValue = msg
            timeLabel.stringValue = ""
            timeLabel.isHidden = true
            hideAfter = 3.0
        }

        isHoverCloseAllowed = allowHoverClose
        updateCloseButtonVisibility(animated: false)

        let extraTimeWidth: CGFloat = timeLabel.isHidden ? 0 : (timeLabel.intrinsicContentSize.width + 10)
        let closeReserve: CGFloat = allowHoverClose ? 22 : 0
        let fitWidth = min(440, max(210, 16 + 8 + 9 + 45 + 10 + label.intrinsicContentSize.width + extraTimeWidth + closeReserve + 18))

        // AppKit uses a bottom-left origin: visibleFrame.minY is the bottom edge above the Dock.
        applyFrame(fitWidth: fitWidth, force: !isVisible)
        orderFrontRegardless()

        if let delay = hideAfter {
            let item = DispatchWorkItem { [weak self] in
                guard let self, self.showGeneration == expectedGeneration else { return }
                if case .recording = self.currentState {
                    DiagnosticsLogStore.shared.record(category: "hud", event: "recording_auto_hide_blocked")
                    return
                }
                if case .processing = self.currentState {
                    DiagnosticsLogStore.shared.record(category: "hud", event: "processing_auto_hide_blocked")
                    return
                }
                self.orderOut(nil)
            }
            autoHideWorkItem = item
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: item)
        }
    }

    /// Lightweight update for the 0.08s recording meter timer.
    /// Avoids resetting hover/frame/window ordering 12.5 times per second during long recordings (Row 166 #3).
    func updateRecording(elapsed: TimeInterval, level: CGFloat, settings: AppSettings) {
        if case .recording = currentState {
            cancelAutoHide()
            let secs = max(0, Int(elapsed))
            waveformView.pushLevel(level)
            timeLabel.stringValue = String(format: "%d:%02d", secs / 60, secs % 60)
            timeLabel.isHidden = false
            currentState = .recording(elapsed: elapsed, level: level)

            let extraTimeWidth = timeLabel.intrinsicContentSize.width + 10
            let closeReserve: CGFloat = isHoverCloseAllowed ? 22 : 0
            let fitWidth = min(440, max(210, 16 + 8 + 9 + 45 + 10 + label.intrinsicContentSize.width + extraTimeWidth + closeReserve + 18))
            if abs(fitWidth - lastFitWidth) >= 2.0 {
                applyFrame(fitWidth: fitWidth, force: false)
            }
            if !isVisible {
                orderFrontRegardless()
            }
        } else {
            show(state: .recording(elapsed: elapsed, level: level), settings: settings)
        }
    }

    private func applyFrame(fitWidth: CGFloat, force: Bool) {
        guard force || abs(fitWidth - lastFitWidth) >= 1.0 || !isVisible else { return }
        if let frame = activeScreen()?.visibleFrame ?? NSScreen.main?.visibleFrame {
            let x = frame.midX - (fitWidth / 2.0)
            let y = frame.minY + bottomMargin
            setFrame(NSRect(x: x.rounded(), y: y.rounded(), width: fitWidth.rounded(), height: panelHeight), display: true)
            lastFitWidth = fitWidth
        }
    }

    func gestureRecognizer(_ gestureRecognizer: NSGestureRecognizer, shouldAttemptToRecognizeWith event: NSEvent) -> Bool {
        if !closeButton.isHidden && closeButton.alphaValue > 0.01 {
            let point = container.convert(event.locationInWindow, from: nil)
            if closeButton.frame.insetBy(dx: -4, dy: -4).contains(point) {
                return false
            }
        }
        return true
    }

    private func setHovered(_ hovering: Bool) {
        isHovered = hovering
        updateCloseButtonVisibility(animated: true)
    }

    private func updateCloseButtonVisibility(animated: Bool) {
        let shouldShow = isHovered && isHoverCloseAllowed
        let targetAlpha: CGFloat = shouldShow ? 1.0 : 0.0
        let targetTimeAlpha: CGFloat = (shouldShow && !timeLabel.isHidden) ? 0.0 : 1.0
        if shouldShow {
            closeButton.isHidden = false
        }
        if animated {
            NSAnimationContext.runAnimationGroup({ ctx in
                ctx.duration = 0.14
                ctx.allowsImplicitAnimation = true
                closeButton.animator().alphaValue = targetAlpha
                timeLabel.animator().alphaValue = targetTimeAlpha
            }, completionHandler: { [weak self] in
                guard let self else { return }
                if !self.isHovered || !self.isHoverCloseAllowed {
                    self.closeButton.isHidden = true
                }
            })
        } else {
            closeButton.alphaValue = targetAlpha
            closeButton.isHidden = !shouldShow
            timeLabel.alphaValue = targetTimeAlpha
        }
    }

    @objc private func handleCapsuleClicked() {
        onCapsuleClick?()
    }

    @objc private func handleCloseClicked() {
        DiagnosticsLogStore.shared.record(category: "hud", event: "click_hide")
        hideNow()
        onHide?()
    }

    @objc private func handleContextHideClicked() {
        DiagnosticsLogStore.shared.record(category: "hud", event: "context_hide")
        hideNow()
        onHide?()
    }

    func cancelAutoHide() {
        autoHideWorkItem?.cancel()
        autoHideWorkItem = nil
    }

    func hideNow() {
        showGeneration &+= 1
        currentState = nil
        lastFitWidth = 0
        cancelAutoHide()
        stopProcessingAnimation()
        isHovered = false
        closeButton.alphaValue = 0.0
        closeButton.isHidden = true
        timeLabel.alphaValue = 1.0
        orderOut(nil)
    }

    private func startProcessingAnimation() {
        let timer = Timer(timeInterval: 0.08, repeats: true) { [weak self] _ in
            self?.waveformView.setProcessingPulse()
        }
        RunLoop.main.add(timer, forMode: .common)
        processingTimer = timer
    }

    private func stopProcessingAnimation() {
        processingTimer?.invalidate()
        processingTimer = nil
    }

    private func activeScreen() -> NSScreen? {
        if let keyScreen = NSApp.keyWindow?.screen {
            return keyScreen
        }
        if let mainScreen = NSScreen.main {
            return mainScreen
        }
        return NSScreen.screens.first
    }
}
