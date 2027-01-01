import Foundation
import Combine

@MainActor
final class AppSettings: ObservableObject {
    static let defaultPort = ServerUrlPolicy.defaultPort
    static let sourceBluetooth = "bluetooth"
    static let sourcePhone = "phone"

    private enum Keys {
        static let serverAddress = "malgeul.serverAddress"
        static let serverPortOverride = "malgeul.serverPortOverride"
        static let requireTailnet = "malgeul.requireTailnet"
        static let model = "malgeul.model"
        static let language = "malgeul.language"
        static let audioFormat = "malgeul.audioFormat"
        static let preferBluetoothMic = "malgeul.preferBluetoothMic"
        static let lastRecordingSource = "malgeul.lastRecordingSource"
        static let wordHints = "malgeul.wordHints"
        static let wordHintItems = "malgeul.wordHintItems"
        static let saveHistory = "malgeul.saveHistory"
        static let autoCopyTranscript = "malgeul.autoCopyTranscript"
        static let transcribePath = "malgeul.api.transcribePath"
        static let healthPath = "malgeul.api.healthPath"
        static let fileFieldName = "malgeul.api.fileFieldName"
    }

    @Published var serverAddress: String {
        didSet { defaults.set(serverAddress, forKey: Keys.serverAddress) }
    }
    @Published var serverPortOverride: String {
        didSet { defaults.set(serverPortOverride, forKey: Keys.serverPortOverride) }
    }
    @Published var requireTailnet: Bool {
        didSet { defaults.set(requireTailnet, forKey: Keys.requireTailnet) }
    }
    @Published var selectedModel: TranscriptionModel {
        didSet { defaults.set(selectedModel.rawValue, forKey: Keys.model) }
    }
    @Published var selectedLanguage: AppLanguage {
        didSet { defaults.set(selectedLanguage.rawValue, forKey: Keys.language) }
    }
    @Published var audioFormat: AudioFormatOption {
        didSet { defaults.set(audioFormat.rawValue, forKey: Keys.audioFormat) }
    }
    @Published var preferBluetoothMic: Bool {
        didSet { defaults.set(preferBluetoothMic, forKey: Keys.preferBluetoothMic) }
    }
    @Published var lastRecordingSource: String {
        didSet { defaults.set(lastRecordingSource, forKey: Keys.lastRecordingSource) }
    }
    @Published var wordHintItems: [String] {
        didSet {
            defaults.set(wordHintItems, forKey: Keys.wordHintItems)
            let joined = wordHintItems.joined(separator: ", ")
            if wordHints != joined {
                wordHints = joined
            }
        }
    }
    @Published var wordHints: String {
        didSet { defaults.set(wordHints, forKey: Keys.wordHints) }
    }
    @Published var saveHistoryLocally: Bool {
        didSet { defaults.set(saveHistoryLocally, forKey: Keys.saveHistory) }
    }
    @Published var autoCopyTranscript: Bool {
        didSet { defaults.set(autoCopyTranscript, forKey: Keys.autoCopyTranscript) }
    }
    @Published var transcribePath: String {
        didSet { defaults.set(transcribePath, forKey: Keys.transcribePath) }
    }
    @Published var healthPath: String {
        didSet { defaults.set(healthPath, forKey: Keys.healthPath) }
    }
    @Published var fileFieldName: String {
        didSet { defaults.set(fileFieldName, forKey: Keys.fileFieldName) }
    }

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.serverAddress = defaults.string(forKey: Keys.serverAddress) ?? ""
        self.serverPortOverride = defaults.string(forKey: Keys.serverPortOverride) ?? ""
        self.requireTailnet = defaults.object(forKey: Keys.requireTailnet) as? Bool ?? true
        let modelRaw = defaults.string(forKey: Keys.model) ?? TranscriptionModel.turbo.rawValue
        self.selectedModel = TranscriptionModel(rawValue: modelRaw) ?? .turbo
        let langRaw = defaults.string(forKey: Keys.language) ?? AppLanguage.system.rawValue
        self.selectedLanguage = AppLanguage(rawValue: langRaw) ?? .system
        let fmtRaw = defaults.string(forKey: Keys.audioFormat) ?? AudioFormatOption.wav16k.rawValue
        self.audioFormat = AudioFormatOption(rawValue: fmtRaw) ?? .wav16k
        self.preferBluetoothMic = defaults.object(forKey: Keys.preferBluetoothMic) as? Bool ?? true
        self.lastRecordingSource = defaults.string(forKey: Keys.lastRecordingSource) ?? ""
        let legacyHints = defaults.string(forKey: Keys.wordHints) ?? ""
        let storedItems = defaults.stringArray(forKey: Keys.wordHintItems)
        let migratedItems: [String]
        if let storedItems {
            migratedItems = Self.normalizedWordHints(from: storedItems)
        } else {
            migratedItems = Self.parseWordHints(legacyHints)
        }
        self.wordHintItems = migratedItems
        self.wordHints = migratedItems.joined(separator: ", ")
        if storedItems == nil && !migratedItems.isEmpty {
            defaults.set(migratedItems, forKey: Keys.wordHintItems)
        }
        self.saveHistoryLocally = defaults.object(forKey: Keys.saveHistory) as? Bool ?? true
        self.autoCopyTranscript = defaults.object(forKey: Keys.autoCopyTranscript) as? Bool ?? true
        self.transcribePath = defaults.string(forKey: Keys.transcribePath) ?? TranscriptionAPIConfig.defaultTranscribePath
        self.healthPath = defaults.string(forKey: Keys.healthPath) ?? TranscriptionAPIConfig.defaultHealthPath
        self.fileFieldName = defaults.string(forKey: Keys.fileFieldName) ?? TranscriptionAPIConfig.defaultFileFieldName
    }

    func resetAPIDefaults() {
        transcribePath = TranscriptionAPIConfig.defaultTranscribePath
        healthPath = TranscriptionAPIConfig.defaultHealthPath
        fileFieldName = TranscriptionAPIConfig.defaultFileFieldName
        serverPortOverride = ""
    }

    /// Adds one or more word hints (splits pasted comma/newline lists), trimming whitespace and deduplicating case-insensitively.
    @discardableResult
    func addWordHint(_ raw: String) -> Int {
        let candidates = Self.parseWordHints(raw)
        guard !candidates.isEmpty else { return 0 }
        var seen = Set(wordHintItems.map { $0.lowercased() })
        var added = 0
        var updated = wordHintItems
        for term in candidates {
            let key = term.lowercased()
            if seen.insert(key).inserted {
                updated.append(term)
                added += 1
            }
        }
        if added > 0 {
            wordHintItems = updated
        }
        return added
    }

    func removeWordHint(_ term: String) {
        wordHintItems.removeAll { $0 == term }
    }

    /// Formats the transcription `prompt` field matching Android `SettingsStore.transcribePrompt()`.
    /// Returns `nil` when no word hints are configured so the server wrapper injects its own default prompt.
    func transcribePrompt() -> String? {
        guard !wordHintItems.isEmpty else { return nil }
        return Self.buildPrompt(from: wordHintItems)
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

    /// Canonical server URL validation delegating to `ServerUrlPolicy` (Android v1.0.0 parity).
    func validateServerURL() -> ServerURLValidation {
        let trimmedPort = serverPortOverride.trimmingCharacters(in: .whitespacesAndNewlines)
        let parsedPort: Int?
        if trimmedPort.isEmpty {
            parsedPort = nil
        } else if let valid = ServerUrlPolicy.parsePortOverride(trimmedPort) {
            parsedPort = valid
        } else {
            return .rejected(.malformed)
        }
        return ServerUrlPolicy.validate(
            raw: serverAddress,
            portOverride: parsedPort,
            requireTailnet: requireTailnet
        )
    }

    /// Normalizes a bare IP/MagicDNS host (appends :8000 or portOverride) or full http/https URL.
    func normalizedBaseURL() -> URL? {
        if case .ok(let url) = validateServerURL() {
            return url
        }
        return nil
    }

    /// Validates whether a host belongs to Tailscale CGNAT (100.64.0.0/10) or *.ts.net.
    nonisolated static func isTailscaleHost(_ host: String) -> Bool {
        ServerUrlPolicy.isTailnetHost(host)
    }

    var apiConfig: TranscriptionAPIConfig {
        TranscriptionAPIConfig(
            transcribePath: transcribePath,
            healthPath: healthPath,
            fileFieldName: fileFieldName
        )
    }

    func lastRecordingSourceDisplay() -> String {
        switch lastRecordingSource {
        case Self.sourceBluetooth:
            return t("last_source_bluetooth")
        case Self.sourcePhone:
            return t("last_source_phone")
        default:
            return t("last_source_none")
        }
    }

    func t(_ key: String) -> String {
        L10n.string(key, language: selectedLanguage)
    }

    func tf(_ key: String, _ args: CVarArg...) -> String {
        let template = L10n.string(key, language: selectedLanguage)
        return String(format: template, locale: L10n.localeFor(language: selectedLanguage), arguments: args)
    }
}
