import Foundation

/// Bounded 200-item transcript history with failed-audio recovery under Application Support.
/// User-facing content history stays visible in the menu bar; diagnostic logs remain strictly separate (Row 136).
final class HistoryStore {
    static let shared = HistoryStore()
    static let maxRecords = 200

    private(set) var records: [TranscriptionRecord] = []
    private let fm = FileManager.default
    private let encoder: JSONEncoder = {
        let enc = JSONEncoder()
        enc.dateEncodingStrategy = .iso8601
        return enc
    }()
    private let decoder: JSONDecoder = {
        let dec = JSONDecoder()
        dec.dateDecodingStrategy = .iso8601
        return dec
    }()

    var storageDirectory: URL {
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory
        let dir = appSupport.appendingPathComponent("Malgeul", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    var audioDirectory: URL {
        let dir = storageDirectory.appendingPathComponent("audio_pending", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    private var historyFileURL: URL {
        storageDirectory.appendingPathComponent("history.json")
    }

    private init() {
        load()
    }

    var latestCompleted: TranscriptionRecord? {
        records.first(where: { $0.status == .completed && !$0.isDiscarded && !$0.text.isEmpty })
    }

    var latestFailedWithAudio: TranscriptionRecord? {
        records.first(where: { $0.status == .failed && !$0.isDiscarded && audioURL(for: $0) != nil })
    }

    func audioURL(for record: TranscriptionRecord) -> URL? {
        guard let filename = record.audioFilename, !filename.isEmpty else { return nil }
        let url = audioDirectory.appendingPathComponent(filename)
        return fm.fileExists(atPath: url.path) ? url : nil
    }

    func add(_ record: TranscriptionRecord) {
        records.insert(record, at: 0)
        trimToMax()
        save()
    }

    func update(_ record: TranscriptionRecord) {
        guard let idx = records.firstIndex(where: { $0.id == record.id }) else { return }
        records[idx] = record
        save()
    }

    func deleteAudio(for record: TranscriptionRecord) {
        guard let filename = record.audioFilename, !filename.isEmpty else { return }
        let url = audioDirectory.appendingPathComponent(filename)
        try? fm.removeItem(at: url)
    }

    func clearAll() {
        for rec in records {
            deleteAudio(for: rec)
        }
        records.removeAll()
        save()
    }

    func recoverOnStartup(language: AppLanguage) {
        var changed = false
        for i in records.indices {
            if records[i].status == .uploading || records[i].status == .transcribing || records[i].status == .queued {
                records[i].status = .failed
                records[i].errorMessage = L10n.string("err_interrupted", language: language)
                changed = true
            }
        }
        if changed {
            save()
        }
    }

    private func trimToMax() {
        guard records.count > Self.maxRecords else { return }
        let removed = records.suffix(from: Self.maxRecords)
        for rec in removed {
            deleteAudio(for: rec)
        }
        records = Array(records.prefix(Self.maxRecords))
    }

    private func load() {
        guard fm.fileExists(atPath: historyFileURL.path),
              let data = try? Data(contentsOf: historyFileURL),
              let decoded = try? decoder.decode([TranscriptionRecord].self, from: data) else {
            records = []
            return
        }
        records = decoded
    }

    private func save() {
        guard let data = try? encoder.encode(records) else { return }
        try? data.write(to: historyFileURL, options: .atomic)
    }
}
