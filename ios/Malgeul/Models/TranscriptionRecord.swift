import Foundation

enum TranscriptionStatus: String, Codable {
    case queued
    case uploading
    case transcribing
    case completed
    case failed
    case cancelled
}

struct TranscriptionRecord: Identifiable, Codable, Equatable {
    let id: UUID
    let createdAt: Date
    let durationSeconds: TimeInterval
    let modelRawValue: String
    let languageRawValue: String
    var text: String
    var status: TranscriptionStatus
    var errorMessage: String?
    var audioFilename: String?
    var audioFormatRawValue: String
    var wordHints: String
    var discarded: Bool?

    init(
        id: UUID,
        createdAt: Date,
        durationSeconds: TimeInterval,
        modelRawValue: String,
        languageRawValue: String,
        text: String,
        status: TranscriptionStatus,
        errorMessage: String?,
        audioFilename: String?,
        audioFormatRawValue: String,
        wordHints: String,
        discarded: Bool = false
    ) {
        self.id = id
        self.createdAt = createdAt
        self.durationSeconds = durationSeconds
        self.modelRawValue = modelRawValue
        self.languageRawValue = languageRawValue
        self.text = text
        self.status = status
        self.errorMessage = errorMessage
        self.audioFilename = audioFilename
        self.audioFormatRawValue = audioFormatRawValue
        self.wordHints = wordHints
        self.discarded = discarded
    }

    var isDiscarded: Bool {
        discarded ?? false
    }

    var model: TranscriptionModel {
        TranscriptionModel(rawValue: modelRawValue) ?? .turbo
    }

    var audioFormat: AudioFormatOption {
        AudioFormatOption(rawValue: audioFormatRawValue) ?? .wav16k
    }

    var formattedDuration: String {
        let total = max(0, Int(durationSeconds.rounded()))
        let m = total / 60
        let s = total % 60
        return String(format: "%d:%02d", m, s)
    }
}
