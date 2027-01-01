import Foundation
import Combine

/// Stores optional recent transcription history locally on device.
/// Ported behaviors from Android `TranscriptionStore.kt` (v1.0.0):
/// - Max 200 records, trimming oldest completed entries first so failed retry audio is preserved.
/// - Startup recovery marks interrupted in-flight records as retryable (`queued`) or `failed`.
@MainActor
final class HistoryStore: ObservableObject {
    @Published private(set) var records: [TranscriptionRecord] = []

    private let maxRecords = 200
    private let fm = FileManager.default

    private var baseDirectory: URL {
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory
        let dir = appSupport.appendingPathComponent("Malgeul", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    private var audioDirectory: URL {
        let dir = baseDirectory.appendingPathComponent("Recordings", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    private var indexURL: URL {
        baseDirectory.appendingPathComponent("history_v1.json")
    }

    init() {
        load()
    }

    func load() {
        guard fm.fileExists(atPath: indexURL.path),
              let data = try? Data(contentsOf: indexURL) else {
            records = []
            return
        }
        do {
            let decoded = try JSONDecoder().decode([TranscriptionRecord].self, from: data)
            records = decoded.sorted(by: { $0.createdAt > $1.createdAt })
        } catch {
            let backupURL = baseDirectory.appendingPathComponent("history_v1.json.broken")
            try? fm.removeItem(at: backupURL)
            try? fm.copyItem(at: indexURL, to: backupURL)
            DiagnosticsLogStore.shared.record(category: "history", event: "corrupt_index_backed_up")
            records = []
        }
    }

    /// Recovers records interrupted when the app closed during uploading/transcribing.
    func recoverOnStartup(language: AppLanguage) {
        var changed = false
        for i in records.indices {
            let st = records[i].status
            if st == .uploading || st == .transcribing || st == .queued {
                if audioURL(for: records[i]) != nil {
                    if st != .queued {
                        records[i].status = .queued
                        records[i].errorMessage = nil
                        changed = true
                    }
                } else {
                    records[i].status = .failed
                    records[i].errorMessage = L10n.string("error_store_interrupted", language: language)
                    records[i].audioFilename = nil
                    changed = true
                }
            }
        }
        if changed {
            save()
            DiagnosticsLogStore.shared.record(category: "history", event: "recovered_interrupted_records")
        }
    }

    /// Copies a temporary recording into persistent app storage for retry safety.
    func persistAudio(from tempURL: URL, id: UUID, fileExtension: String) -> String? {
        let filename = "\(id.uuidString).\(fileExtension)"
        let destination = audioDirectory.appendingPathComponent(filename)
        try? fm.removeItem(at: destination)
        do {
            try fm.copyItem(at: tempURL, to: destination)
            return filename
        } catch {
            DiagnosticsLogStore.shared.record(category: "history", event: "persist_audio_failed \(error.localizedDescription)")
            return nil
        }
    }

    func audioURL(for record: TranscriptionRecord) -> URL? {
        guard let filename = record.audioFilename else { return nil }
        let url = audioDirectory.appendingPathComponent(filename)
        return fm.fileExists(atPath: url.path) ? url : nil
    }

    func upsert(_ record: TranscriptionRecord, persistToDisk: Bool) {
        if let idx = records.firstIndex(where: { $0.id == record.id }) {
            records[idx] = record
        } else {
            records.insert(record, at: 0)
        }
        if record.status == .completed, !record.isDiscarded, !record.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            SharedDictationBridge.saveLatestTranscript(record.text)
        }
        trimIfNeeded()
        if persistToDisk {
            save()
        }
    }

    func removeAudioAfterSuccess(for recordID: UUID, persistToDisk: Bool) {
        guard let idx = records.firstIndex(where: { $0.id == recordID }) else { return }
        deleteAudioFile(named: records[idx].audioFilename)
        records[idx].audioFilename = nil
        if persistToDisk {
            save()
        }
    }

    func delete(_ record: TranscriptionRecord) {
        deleteAudioFile(named: record.audioFilename)
        records.removeAll(where: { $0.id == record.id })
        save()
    }

    func clearAll() {
        for item in records {
            deleteAudioFile(named: item.audioFilename)
        }
        records.removeAll()
        SharedDictationBridge.clearLatestTranscript()
        save()
    }

    /// Trims oldest completed entries first so failed retry audio is preserved.
    private func trimIfNeeded() {
        while records.count > maxRecords {
            if let doneIdx = records.lastIndex(where: { $0.status == .completed }) {
                deleteAudioFile(named: records[doneIdx].audioFilename)
                records.remove(at: doneIdx)
            } else {
                let oldest = records.removeLast()
                deleteAudioFile(named: oldest.audioFilename)
            }
        }
    }

    private func deleteAudioFile(named filename: String?) {
        guard let filename else { return }
        let url = audioDirectory.appendingPathComponent(filename)
        try? fm.removeItem(at: url)
    }

    private func save() {
        guard let data = try? JSONEncoder().encode(records) else { return }
        try? data.write(to: indexURL, options: .atomic)
    }
}
