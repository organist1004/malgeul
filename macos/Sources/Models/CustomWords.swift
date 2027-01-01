import Foundation

/// Single correction pair synced with the transcription server (`/api/v1/words`).
/// The server is the single source of truth and performs all replacement processing.
struct WordCorrection: Codable, Equatable, Hashable {
    let from: String
    let to: String
}

/// Payload schema matching `transcribe_wrapper.py` `/api/v1/words` (Row 157 / Row 167).
struct CustomWordsPayload: Codable, Equatable {
    static let maxWordLength = 200
    static let maxCorrections = 500
    static let maxHintWords = 500

    var corrections: [WordCorrection]
    var hintWords: [String]
    var updatedAt: String

    enum CodingKeys: String, CodingKey {
        case corrections
        case hintWords = "hint_words"
        case updatedAt = "updated_at"
    }

    init(
        corrections: [WordCorrection] = [],
        hintWords: [String] = [],
        updatedAt: String = ""
    ) {
        self.corrections = corrections
        self.hintWords = hintWords
        self.updatedAt = updatedAt
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.corrections = try container.decodeIfPresent([WordCorrection].self, forKey: .corrections) ?? []
        self.hintWords = try container.decodeIfPresent([String].self, forKey: .hintWords) ?? []
        self.updatedAt = try container.decodeIfPresent(String.self, forKey: .updatedAt) ?? ""
    }

    /// Validates a single word or phrase against the server rules before sending.
    static func cleanAndValidate(_ raw: String) -> String? {
        let cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty, cleaned.count <= maxWordLength else {
            return nil
        }
        let hasControl = cleaned.unicodeScalars.contains { scalar in
            scalar.value < 32 || scalar.value == 127
        }
        guard !hasControl else {
            return nil
        }
        return cleaned
    }
}
