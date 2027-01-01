import Foundation
import Carbon
import Combine

struct HotKeyConfig: Codable, Equatable {
    var keyCode: UInt32
    var carbonModifiers: UInt32

    static let defaultControlShiftSpace = HotKeyConfig(
        keyCode: UInt32(kVK_Space),
        carbonModifiers: UInt32(controlKey | shiftKey)
    )

    var displayString: String {
        var parts: [String] = []
        if carbonModifiers & UInt32(controlKey) != 0 { parts.append("⌃") }
        if carbonModifiers & UInt32(optionKey) != 0 { parts.append("⌥") }
        if carbonModifiers & UInt32(shiftKey) != 0 { parts.append("⇧") }
        if carbonModifiers & UInt32(cmdKey) != 0 { parts.append("⌘") }
        parts.append(Self.keyName(for: keyCode))
        return parts.joined(separator: "")
    }

    static func keyName(for keyCode: UInt32) -> String {
        switch Int(keyCode) {
        case kVK_Space: return "Space"
        case kVK_Return: return "Return"
        case kVK_Tab: return "Tab"
        case kVK_Escape: return "Esc"
        case kVK_Delete: return "Delete"
        case kVK_ANSI_A: return "A"
        case kVK_ANSI_B: return "B"
        case kVK_ANSI_C: return "C"
        case kVK_ANSI_D: return "D"
        case kVK_ANSI_E: return "E"
        case kVK_ANSI_F: return "F"
        case kVK_ANSI_G: return "G"
        case kVK_ANSI_H: return "H"
        case kVK_ANSI_I: return "I"
        case kVK_ANSI_J: return "J"
        case kVK_ANSI_K: return "K"
        case kVK_ANSI_L: return "L"
        case kVK_ANSI_M: return "M"
        case kVK_ANSI_N: return "N"
        case kVK_ANSI_O: return "O"
        case kVK_ANSI_P: return "P"
        case kVK_ANSI_Q: return "Q"
        case kVK_ANSI_R: return "R"
        case kVK_ANSI_S: return "S"
        case kVK_ANSI_T: return "T"
        case kVK_ANSI_U: return "U"
        case kVK_ANSI_V: return "V"
        case kVK_ANSI_W: return "W"
        case kVK_ANSI_X: return "X"
        case kVK_ANSI_Y: return "Y"
        case kVK_ANSI_Z: return "Z"
        case kVK_ANSI_0: return "0"
        case kVK_ANSI_1: return "1"
        case kVK_ANSI_2: return "2"
        case kVK_ANSI_3: return "3"
        case kVK_ANSI_4: return "4"
        case kVK_ANSI_5: return "5"
        case kVK_ANSI_6: return "6"
        case kVK_ANSI_7: return "7"
        case kVK_ANSI_8: return "8"
        case kVK_ANSI_9: return "9"
        case kVK_F1: return "F1"
        case kVK_F2: return "F2"
        case kVK_F3: return "F3"
        case kVK_F4: return "F4"
        case kVK_F5: return "F5"
        case kVK_F6: return "F6"
        case kVK_F7: return "F7"
        case kVK_F8: return "F8"
        case kVK_F9: return "F9"
        case kVK_F10: return "F10"
        case kVK_F11: return "F11"
        case kVK_F12: return "F12"
        default: return "Key(\(keyCode))"
        }
    }
}

enum HotKeyMode: String, CaseIterable, Codable {
    case toggle = "toggle"
    case pushToTalk = "pushToTalk"
}

extension Notification.Name {
    static let malgeulSettingsChanged = Notification.Name("com.sulhee.malgeul.macos.settingsChanged")
    static let malgeulLanguageChanged = Notification.Name("com.sulhee.malgeul.macos.languageChanged")
    static let malgeulHotKeyChanged = Notification.Name("com.sulhee.malgeul.macos.hotKeyChanged")
}

final class AppSettings: ObservableObject {
    static let shared = AppSettings()
    static let defaultPort = ServerUrlPolicy.defaultPort

    private enum Keys {
        static let serverAddress = "malgeul.serverAddress"
        static let serverPortOverride = "malgeul.serverPortOverride"
        static let requireTailnet = "malgeul.requireTailnet"
        static let model = "malgeul.model"
        static let language = "malgeul.language"
        static let audioFormat = "malgeul.audioFormat"
        static let wordHints = "malgeul.wordHints"
        static let saveHistory = "malgeul.saveHistory"
        static let transcribePath = "malgeul.api.transcribePath"
        static let healthPath = "malgeul.api.healthPath"
        static let fileFieldName = "malgeul.api.fileFieldName"
        static let autoPasteEnabled = "malgeul.macos.autoPasteEnabled"
        static let autoSendEnter = "malgeul.macos.autoSendEnter"
        static let hudKeepVisible = "malgeul.macos.hudKeepVisible"
        static let selectedMicUID = "malgeul.macos.selectedMicUID"
        static let hotKeyConfig = "malgeul.macos.hotKeyConfig"
        static let hotKeyMode = "malgeul.macos.hotKeyMode"
    }

    private let defaults: UserDefaults

    var serverAddress: String {
        didSet { defaults.set(serverAddress, forKey: Keys.serverAddress); notifyChanged() }
    }
    var serverPortOverride: String {
        didSet { defaults.set(serverPortOverride, forKey: Keys.serverPortOverride); notifyChanged() }
    }
    var requireTailnet: Bool {
        didSet { defaults.set(requireTailnet, forKey: Keys.requireTailnet); notifyChanged() }
    }
    var selectedModel: TranscriptionModel {
        didSet { defaults.set(selectedModel.rawValue, forKey: Keys.model); notifyChanged() }
    }
    var selectedLanguage: AppLanguage {
        didSet {
            defaults.set(selectedLanguage.rawValue, forKey: Keys.language)
            NotificationCenter.default.post(name: .malgeulLanguageChanged, object: nil)
            notifyChanged()
        }
    }
    var audioFormat: AudioFormatOption {
        didSet { defaults.set(audioFormat.rawValue, forKey: Keys.audioFormat); notifyChanged() }
    }
    var wordHints: String {
        didSet { defaults.set(wordHints, forKey: Keys.wordHints); notifyChanged() }
    }
    var saveHistoryLocally: Bool {
        didSet { defaults.set(saveHistoryLocally, forKey: Keys.saveHistory); notifyChanged() }
    }
    var transcribePath: String {
        didSet { defaults.set(transcribePath, forKey: Keys.transcribePath); notifyChanged() }
    }
    var healthPath: String {
        didSet { defaults.set(healthPath, forKey: Keys.healthPath); notifyChanged() }
    }
    var fileFieldName: String {
        didSet { defaults.set(fileFieldName, forKey: Keys.fileFieldName); notifyChanged() }
    }
    var autoPasteEnabled: Bool {
        didSet { defaults.set(autoPasteEnabled, forKey: Keys.autoPasteEnabled); notifyChanged() }
    }
    var autoSendEnterAfterPaste: Bool {
        didSet { defaults.set(autoSendEnterAfterPaste, forKey: Keys.autoSendEnter); notifyChanged() }
    }
    var hudKeepVisibleAfterTranscription: Bool {
        didSet { defaults.set(hudKeepVisibleAfterTranscription, forKey: Keys.hudKeepVisible); notifyChanged() }
    }
    /// Empty string means follow the macOS system default input device.
    var selectedMicUID: String {
        didSet { defaults.set(selectedMicUID, forKey: Keys.selectedMicUID); notifyChanged() }
    }
    var hotKeyConfig: HotKeyConfig {
        didSet {
            if let data = try? JSONEncoder().encode(hotKeyConfig) {
                defaults.set(data, forKey: Keys.hotKeyConfig)
            }
            NotificationCenter.default.post(name: .malgeulHotKeyChanged, object: nil)
            notifyChanged()
        }
    }
    var hotKeyMode: HotKeyMode {
        didSet {
            defaults.set(hotKeyMode.rawValue, forKey: Keys.hotKeyMode)
            NotificationCenter.default.post(name: .malgeulHotKeyChanged, object: nil)
            notifyChanged()
        }
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.serverAddress = defaults.string(forKey: Keys.serverAddress) ?? ""
        self.serverPortOverride = defaults.string(forKey: Keys.serverPortOverride) ?? ""
        self.requireTailnet = defaults.object(forKey: Keys.requireTailnet) as? Bool ?? true
        self.selectedModel = TranscriptionModel(rawValue: defaults.string(forKey: Keys.model) ?? "") ?? .turbo
        self.selectedLanguage = AppLanguage(rawValue: defaults.string(forKey: Keys.language) ?? "") ?? .system
        self.audioFormat = AudioFormatOption(rawValue: defaults.string(forKey: Keys.audioFormat) ?? "") ?? .wav16k
        self.wordHints = defaults.string(forKey: Keys.wordHints) ?? ""
        self.saveHistoryLocally = defaults.object(forKey: Keys.saveHistory) as? Bool ?? true
        self.transcribePath = defaults.string(forKey: Keys.transcribePath) ?? TranscriptionAPIConfig.defaultTranscribePath
        self.healthPath = defaults.string(forKey: Keys.healthPath) ?? TranscriptionAPIConfig.defaultHealthPath
        self.fileFieldName = defaults.string(forKey: Keys.fileFieldName) ?? TranscriptionAPIConfig.defaultFileFieldName
        self.autoPasteEnabled = defaults.object(forKey: Keys.autoPasteEnabled) as? Bool ?? true
        self.autoSendEnterAfterPaste = defaults.object(forKey: Keys.autoSendEnter) as? Bool ?? true
        self.hudKeepVisibleAfterTranscription = defaults.object(forKey: Keys.hudKeepVisible) as? Bool ?? false
        self.selectedMicUID = defaults.string(forKey: Keys.selectedMicUID) ?? ""
        if let data = defaults.data(forKey: Keys.hotKeyConfig),
           let decoded = try? JSONDecoder().decode(HotKeyConfig.self, from: data) {
            self.hotKeyConfig = decoded
        } else {
            self.hotKeyConfig = .defaultControlShiftSpace
        }
        self.hotKeyMode = HotKeyMode(rawValue: defaults.string(forKey: Keys.hotKeyMode) ?? "") ?? .toggle
    }

    private func notifyChanged() {
        NotificationCenter.default.post(name: .malgeulSettingsChanged, object: nil)
    }

    var apiConfig: TranscriptionAPIConfig {
        TranscriptionAPIConfig(
            transcribePath: transcribePath,
            healthPath: healthPath,
            fileFieldName: fileFieldName
        )
    }

    var serverURLValidation: ServerURLValidation {
        ServerUrlPolicy.validate(
            raw: serverAddress,
            portOverride: ServerUrlPolicy.parsePortOverride(serverPortOverride),
            requireTailnet: requireTailnet
        )
    }

    var isKorean: Bool {
        L10n.isKorean(language: selectedLanguage)
    }

    func t(_ key: String) -> String {
        L10n.string(key, language: selectedLanguage)
    }

    func tf(_ key: String, _ args: CVarArg...) -> String {
        let template = t(key)
        return String(format: template, locale: L10n.localeFor(language: selectedLanguage), arguments: args)
    }

    nonisolated static func buildPrompt(from items: [String]) -> String? {
        let cleaned = normalizedWordHints(from: items)
        guard !cleaned.isEmpty else { return nil }
        return "자주 등장하는 단어: \(cleaned.joined(separator: ", "))."
    }

    nonisolated static func parseWordHints(_ raw: String) -> [String] {
        let parts = raw.components(separatedBy: CharacterSet(charactersIn: ",\n\r"))
        return normalizedWordHints(from: parts)
    }

    nonisolated static func normalizedWordHints(from items: [String]) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for item in items {
            let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let key = trimmed.lowercased()
            if seen.insert(key).inserted {
                result.append(trimmed)
            }
        }
        return result
    }
}
