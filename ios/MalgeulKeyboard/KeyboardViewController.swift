import UIKit
import ObjectiveC.runtime

/// Custom Keyboard Extension (`com.sulhee.malgeul.keyboard`).
///
/// Respects iOS extension constraints:
/// - Reads the latest completed transcript from App Group `group.com.sulhee.malgeul`.
/// - Safely attempts to launch the main `Malgeul` app (`malgeul://dictate?source=keyboard`)
///   without crashing the keyboard extension process on iOS/iPadOS 18+.
/// - Never displays diagnostic/operational logs (Row 136).
final class KeyboardViewController: UIInputViewController {
    private let titleLabel = UILabel()
    private let statusLabel = UILabel()
    private let insertButton = UIButton(type: .custom)
    private let dictateButton = UIButton(type: .custom)
    private let nextKeyboardButton = UIButton(type: .system)
    private let spaceButton = UIButton(type: .system)
    private let backspaceButton = UIButton(type: .system)
    private let returnButton = UIButton(type: .system)
    private var heightConstraint: NSLayoutConstraint?

    private var isKorean: Bool {
        let preferred = Locale.preferredLanguages.first ?? "en"
        return preferred.lowercased().hasPrefix("ko")
    }

    // High-contrast colors matching the Malgeul app icon (#25316F) and Brand Lavender v4 theme
    private var surfaceColor: UIColor { dynamicColor(light: 0xF7F5FC, dark: 0x12101A) }
    private var cardColor: UIColor { dynamicColor(light: 0xFFFFFF, dark: 0x1D1A29) }
    private var insertNormalColor: UIColor { dynamicColor(light: 0xEBE5F7, dark: 0x2B2442) }
    private var insertPressedColor: UIColor { dynamicColor(light: 0xDDD3F2, dark: 0x392F59) }
    private var insertTextColor: UIColor { dynamicColor(light: 0x2E2257, dark: 0xECE6FB) }
    private var borderColor: UIColor { dynamicColor(light: 0xD4CBE8, dark: 0x453966) }
    private var inkColor: UIColor { dynamicColor(light: 0x1F1930, dark: 0xF2EEF9) }
    private var mutedColor: UIColor { dynamicColor(light: 0x564B70, dark: 0xC4BBD9) }
    private var titleColor: UIColor { dynamicColor(light: 0x25316F, dark: 0xC5CEF8) }

    // Fixed rich indigo matching the Android/iOS Malgeul app icon background so iPadOS dark mode
    // keyboard vibrancy never washes the primary button out to pale lavender.
    private let dictateNormalColor = UIColor(red: 0x25 / 255.0, green: 0x31 / 255.0, blue: 0x6F / 255.0, alpha: 1.0)
    private let dictatePressedColor = UIColor(red: 0x18 / 255.0, green: 0x21 / 255.0, blue: 0x4F / 255.0, alpha: 1.0)

    override func viewDidLoad() {
        super.viewDidLoad()
        configureUI()
        refreshTranscriptStatus()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshTranscriptStatus()
        updateInputModeSwitchVisibility()
    }

    override func textWillChange(_ textInput: UITextInput?) {
        super.textWillChange(textInput)
    }

    override func textDidChange(_ textInput: UITextInput?) {
        super.textDidChange(textInput)
        updateInputModeSwitchVisibility()
    }

    private func configureUI() {
        view.backgroundColor = surfaceColor

        let rootStack = UIStackView()
        rootStack.axis = .vertical
        rootStack.spacing = 10
        rootStack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(rootStack)

        NSLayoutConstraint.activate([
            rootStack.topAnchor.constraint(equalTo: view.topAnchor, constant: 10),
            rootStack.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -10),
            rootStack.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 12),
            rootStack.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -12)
        ])

        if heightConstraint == nil {
            let hc = view.heightAnchor.constraint(equalToConstant: 168)
            hc.priority = .init(999)
            hc.isActive = true
            heightConstraint = hc
        }

        // Header row
        let headerRow = UIStackView()
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 8

        titleLabel.text = isKorean ? "말글" : "Malgeul"
        titleLabel.font = .systemFont(ofSize: 13, weight: .bold)
        titleLabel.textColor = titleColor
        titleLabel.setContentHuggingPriority(.required, for: .horizontal)

        statusLabel.font = .systemFont(ofSize: 12, weight: .medium)
        statusLabel.textColor = mutedColor
        statusLabel.lineBreakMode = .byTruncatingTail
        statusLabel.textAlignment = .right

        headerRow.addArrangedSubview(titleLabel)
        headerRow.addArrangedSubview(statusLabel)
        rootStack.addArrangedSubview(headerRow)

        // Primary action row
        let actionRow = UIStackView()
        actionRow.axis = .horizontal
        actionRow.distribution = .fillEqually
        actionRow.spacing = 10

        configurePrimaryButton(
            insertButton,
            title: isKorean ? "최근 전사 입력" : "Insert Latest",
            symbolName: "text.insert",
            normalBackground: insertNormalColor,
            pressedBackground: insertPressedColor,
            foreground: insertTextColor,
            border: borderColor
        )
        insertButton.addTarget(self, action: #selector(handleInsertLatest), for: .touchUpInside)

        configurePrimaryButton(
            dictateButton,
            title: isKorean ? "말글로 받아쓰기" : "Dictate",
            symbolName: "mic.fill",
            normalBackground: dictateNormalColor,
            pressedBackground: dictatePressedColor,
            foreground: .white,
            border: UIColor(red: 0x3D / 255.0, green: 0x4E / 255.0, blue: 0xA3 / 255.0, alpha: 0.7)
        )
        dictateButton.addTarget(self, action: #selector(handleOpenDictation), for: .touchUpInside)

        actionRow.addArrangedSubview(insertButton)
        actionRow.addArrangedSubview(dictateButton)
        actionRow.heightAnchor.constraint(equalToConstant: 52).isActive = true
        rootStack.addArrangedSubview(actionRow)

        // Editing control row
        let controlRow = UIStackView()
        controlRow.axis = .horizontal
        controlRow.spacing = 8
        controlRow.heightAnchor.constraint(equalToConstant: 42).isActive = true

        configureKeyButton(nextKeyboardButton, symbolName: "globe", title: nil)
        nextKeyboardButton.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)
        nextKeyboardButton.widthAnchor.constraint(equalToConstant: 48).isActive = true

        configureKeyButton(spaceButton, symbolName: nil, title: isKorean ? "스페이스" : "space")
        spaceButton.addTarget(self, action: #selector(handleSpace), for: .touchUpInside)

        configureKeyButton(backspaceButton, symbolName: "delete.left", title: nil)
        backspaceButton.addTarget(self, action: #selector(handleBackspace), for: .touchUpInside)
        backspaceButton.widthAnchor.constraint(equalToConstant: 52).isActive = true

        configureKeyButton(returnButton, symbolName: "return", title: nil)
        returnButton.backgroundColor = insertNormalColor
        returnButton.tintColor = insertTextColor
        returnButton.addTarget(self, action: #selector(handleReturn), for: .touchUpInside)
        returnButton.widthAnchor.constraint(equalToConstant: 56).isActive = true

        controlRow.addArrangedSubview(nextKeyboardButton)
        controlRow.addArrangedSubview(spaceButton)
        controlRow.addArrangedSubview(backspaceButton)
        controlRow.addArrangedSubview(returnButton)
        rootStack.addArrangedSubview(controlRow)

        updateInputModeSwitchVisibility()
    }

    private func configurePrimaryButton(
        _ button: UIButton,
        title: String,
        symbolName: String,
        normalBackground: UIColor,
        pressedBackground: UIColor,
        foreground: UIColor,
        border: UIColor
    ) {
        var config = UIButton.Configuration.plain()
        config.title = title
        config.image = UIImage(systemName: symbolName)?.withRenderingMode(.alwaysTemplate)
        config.imagePadding = 6
        config.baseForegroundColor = foreground
        config.background.backgroundColor = normalBackground
        config.background.cornerRadius = 10
        config.background.strokeColor = border
        config.background.strokeWidth = 1.0
        config.contentInsets = NSDirectionalEdgeInsets(top: 10, leading: 12, bottom: 10, trailing: 12)
        config.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { incoming in
            var outgoing = incoming
            outgoing.font = UIFont.systemFont(ofSize: 14, weight: .semibold)
            outgoing.foregroundColor = foreground
            return outgoing
        }
        button.configuration = config
        button.tintColor = foreground
        button.configurationUpdateHandler = { btn in
            var updated = btn.configuration
            let isPressed = btn.isHighlighted || btn.isSelected
            updated?.background.backgroundColor = isPressed ? pressedBackground : normalBackground
            updated?.baseForegroundColor = foreground
            btn.configuration = updated
            btn.transform = isPressed ? CGAffineTransform(scaleX: 0.98, y: 0.98) : .identity
        }
    }

    private func configureKeyButton(_ button: UIButton, symbolName: String?, title: String?) {
        button.backgroundColor = cardColor
        button.tintColor = inkColor
        button.setTitleColor(inkColor, for: .normal)
        button.layer.cornerRadius = 8
        button.layer.borderWidth = 1
        button.layer.borderColor = borderColor.cgColor
        if let symbolName {
            button.setImage(UIImage(systemName: symbolName), for: .normal)
        }
        if let title {
            button.setTitle(title, for: .normal)
            button.titleLabel?.font = .systemFont(ofSize: 13, weight: .medium)
        }
    }

    private func updateInputModeSwitchVisibility() {
        nextKeyboardButton.isHidden = !needsInputModeSwitchKey
    }

    private func refreshTranscriptStatus() {
        guard hasFullAccess else {
            statusLabel.text = isKorean
                ? "설정에서 전체 접근 허용 필요"
                : "Enable Full Access in Settings"
            return
        }
        if let latest = SharedDictationBridge.loadLatestTranscript() {
            let preview = latest.replacingOccurrences(of: "\n", with: " ")
            statusLabel.text = preview
        } else {
            statusLabel.text = isKorean
                ? "저장된 최근 전사 없음"
                : "No recent transcript yet"
        }
    }

    private func showTemporaryFeedback(_ text: String, resetAfter seconds: TimeInterval = 2.5) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.statusLabel.text = text
            DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { [weak self] in
                guard let self, self.statusLabel.text == text else { return }
                self.refreshTranscriptStatus()
            }
        }
    }

    @objc private func handleInsertLatest() {
        guard hasFullAccess else {
            showTemporaryFeedback(
                isKorean
                    ? "전체 접근 허용 시 최근 전사를 불러올 수 있습니다"
                    : "Allow Full Access to load latest transcript"
            )
            return
        }
        guard let latest = SharedDictationBridge.loadLatestTranscript() else {
            showTemporaryFeedback(
                isKorean
                    ? "먼저 말글에서 녹음·전사해 주세요"
                    : "Record a transcript in Malgeul first"
            )
            return
        }
        textDocumentProxy.insertText(latest)
        showTemporaryFeedback(isKorean ? "입력 완료" : "Inserted", resetAfter: 1.5)
    }

    @objc private func handleOpenDictation() {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            guard self.hasFullAccess else {
                self.showTemporaryFeedback(
                    self.isKorean
                        ? "설정에서 전체 접근 허용 후 다시 눌러 주세요"
                        : "Enable Full Access in Settings first",
                    resetAfter: 3.0
                )
                return
            }

            self.statusLabel.text = self.isKorean ? "말글 여는 중..." : "Opening Malgeul..."
            SharedDictationBridge.requestAutoRecord(source: "keyboard")

            let url = SharedDictationBridge.dictateURL
            self.openHostURLSafely(url)
        }
    }

    /// Crash-proof URL opener for iOS/iPadOS 18+ Keyboard Extensions.
    ///
    /// Why v1.1.2 crashed:
    ///   Passing a capturing Swift `@convention(block)` closure into a raw `unsafeBitCast`
    ///   `method(for:)` pointer on an unchecked responder caused an ABI/memory crash when
    ///   tapped on iPadOS 18+.
    ///
    /// Safe strategy:
    ///   1. Try `extensionContext?.open(url)` first (official, never crashes; calls completion with `false` if blocked).
    ///   2. Only if that fails, walk the responder chain checking `isKind(of: UIApplication)` strictly,
    ///      confirming a real `Method` exists via `class_getInstanceMethod`, and passing `nil` for the
    ///      completionHandler (zero Swift closure / block bridging into raw C IMP).
    ///   3. If iPadOS blocks keyboard-initiated app switches, display a clear inline message without crashing.
    private func openHostURLSafely(_ url: URL) {
        if let context = extensionContext {
            context.open(url) { [weak self] opened in
                DispatchQueue.main.async {
                    guard let self else { return }
                    if opened {
                        self.showTemporaryFeedback(
                            self.isKorean ? "말글 열림" : "Opened Malgeul",
                            resetAfter: 1.2
                        )
                    } else if !self.openViaUIApplicationResponder(url) {
                        self.showOpenBlockedMessage()
                    }
                }
            }
            return
        }

        if !openViaUIApplicationResponder(url) {
            showOpenBlockedMessage()
        }
    }

    private func openViaUIApplicationResponder(_ url: URL) -> Bool {
        guard let appClass = NSClassFromString("UIApplication") else {
            return false
        }

        // Exact Obj-C signature for `-[UIApplication openURL:options:completionHandler:]`
        // Using `UnsafeRawPointer? = nil` avoids Swift-to-ObjC block bridging crashes in extensions.
        typealias OpenURLOptionsIMP = @convention(c) (
            AnyObject,
            Selector,
            NSURL,
            NSDictionary,
            UnsafeRawPointer?
        ) -> Void

        let modernSelector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if current.isKind(of: appClass),
               let cls = object_getClass(current),
               let method = class_getInstanceMethod(cls, modernSelector) {
                let imp = method_getImplementation(method)
                let openFunc = unsafeBitCast(imp, to: OpenURLOptionsIMP.self)
                openFunc(current, modernSelector, url as NSURL, NSDictionary(), nil)
                showTemporaryFeedback(
                    isKorean ? "말글 앱을 여는 중..." : "Opening Malgeul...",
                    resetAfter: 2.0
                )
                return true
            }
            responder = current.next
        }

        return false
    }

    private func showOpenBlockedMessage() {
        showTemporaryFeedback(
            isKorean
                ? "iPadOS 보안 정책으로 자동 전환이 차단됨 · 말글 앱에서 녹음해 주세요"
                : "iPadOS blocked app switch · Please open Malgeul to record",
            resetAfter: 4.0
        )
    }

    @objc private func handleSpace() {
        textDocumentProxy.insertText(" ")
    }

    @objc private func handleBackspace() {
        textDocumentProxy.deleteBackward()
    }

    @objc private func handleReturn() {
        textDocumentProxy.insertText("\n")
    }

    private func dynamicColor(light: UInt32, dark: UInt32) -> UIColor {
        UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: 1.0
            )
        }
    }
}
