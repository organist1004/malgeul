import Foundation

extension Notification.Name {
    static let malgeulCustomWordsChanged = Notification.Name("com.sulhee.malgeul.macos.customWordsChanged")
}

/// Client-side display cache and sync coordinator for `/api/v1/words`.
/// The server remains the single source of truth for all correction and hint processing.
final class CustomWordsStore {
    static let shared = CustomWordsStore()

    private(set) var payload: CustomWordsPayload
    private(set) var isSyncing: Bool = false
    private(set) var lastErrorMessage: String?

    private let cacheURL: URL

    init() {
        let fm = FileManager.default
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory
        let dir = appSupport.appendingPathComponent("Malgeul", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        self.cacheURL = dir.appendingPathComponent("custom_words_cache.json")
        if let data = try? Data(contentsOf: cacheURL),
           let decoded = try? JSONDecoder().decode(CustomWordsPayload.self, from: data) {
            self.payload = decoded
        } else {
            self.payload = CustomWordsPayload()
        }
    }

    func refresh(settings: AppSettings = .shared) async {
        await runSync(operation: "fetch", settings: settings) { validation, config, token in
            try await CustomWordsClient.shared.fetchWords(
                validation: validation,
                config: config,
                bearerToken: token
            )
        }
    }

    func addCorrection(from: String, to: String, settings: AppSettings = .shared) async -> Bool {
        await runSync(operation: "add_correction", settings: settings) { validation, config, token in
            try await CustomWordsClient.shared.addCorrection(
                from: from,
                to: to,
                validation: validation,
                config: config,
                bearerToken: token
            )
        }
    }

    func addHintWord(_ word: String, settings: AppSettings = .shared) async -> Bool {
        await runSync(operation: "add_hint", settings: settings) { validation, config, token in
            try await CustomWordsClient.shared.addHintWord(
                word,
                validation: validation,
                config: config,
                bearerToken: token
            )
        }
    }

    func deleteCorrection(from: String, settings: AppSettings = .shared) async -> Bool {
        await runSync(operation: "delete_correction", settings: settings) { validation, config, token in
            try await CustomWordsClient.shared.deleteCorrection(
                from: from,
                validation: validation,
                config: config,
                bearerToken: token
            )
        }
    }

    func deleteHintWord(_ word: String, settings: AppSettings = .shared) async -> Bool {
        await runSync(operation: "delete_hint", settings: settings) { validation, config, token in
            try await CustomWordsClient.shared.deleteHintWord(
                word,
                validation: validation,
                config: config,
                bearerToken: token
            )
        }
    }

    @discardableResult
    private func runSync(
        operation: String,
        settings: AppSettings,
        work: (ServerURLValidation, TranscriptionAPIConfig, String?) async throws -> CustomWordsPayload
    ) async -> Bool {
        await MainActor.run {
            self.isSyncing = true
            self.lastErrorMessage = nil
            NotificationCenter.default.post(name: .malgeulCustomWordsChanged, object: nil)
        }

        let validation = settings.serverURLValidation
        let config = settings.apiConfig
        let token = KeychainHelper.readToken()
        let lang = settings.selectedLanguage

        do {
            let updated = try await work(validation, config, token)
            await MainActor.run {
                self.payload = updated
                self.isSyncing = false
                self.lastErrorMessage = nil
                self.saveCache(updated)
                DiagnosticsLogStore.shared.record(
                    category: "words",
                    event: "\(operation)_ok corr=\(updated.corrections.count) hints=\(updated.hintWords.count)"
                )
                NotificationCenter.default.post(name: .malgeulCustomWordsChanged, object: nil)
            }
            return true
        } catch let err as CustomWordsError {
            let msg = err.localizedMessage(language: lang)
            await MainActor.run {
                self.isSyncing = false
                self.lastErrorMessage = msg
                DiagnosticsLogStore.shared.record(category: "words", event: "\(operation)_failed err=\(err)")
                NotificationCenter.default.post(name: .malgeulCustomWordsChanged, object: nil)
            }
            return false
        } catch {
            await MainActor.run {
                self.isSyncing = false
                self.lastErrorMessage = error.localizedDescription
                DiagnosticsLogStore.shared.record(category: "words", event: "\(operation)_failed err=\(error.localizedDescription)")
                NotificationCenter.default.post(name: .malgeulCustomWordsChanged, object: nil)
            }
            return false
        }
    }

    private func saveCache(_ value: CustomWordsPayload) {
        if let data = try? JSONEncoder().encode(value) {
            try? data.write(to: cacheURL, options: .atomic)
        }
    }
}
