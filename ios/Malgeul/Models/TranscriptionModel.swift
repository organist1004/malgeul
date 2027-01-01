import Foundation

/// Models matching Malgeul Android v0.9.0 settings UI.
/// Verify exact `apiValue` strings against the Mac server's supported model identifiers.
enum TranscriptionModel: String, CaseIterable, Identifiable, Codable {
    case turbo = "turbo"
    case largeV3 = "large-v3"
    case cohereTranscribe = "cohere"

    var id: String { rawValue }

    var localizationKey: String {
        switch self {
        case .turbo: return "model_turbo"
        case .largeV3: return "model_large_v3"
        case .cohereTranscribe: return "model_cohere"
        }
    }

    var shortName: String {
        switch self {
        case .turbo: return "Turbo"
        case .largeV3: return "Large-v3"
        case .cohereTranscribe: return "Cohere Transcribe 2.0"
        }
    }
}

enum AppLanguage: String, CaseIterable, Identifiable, Codable {
    case system = "system"
    case english = "en"
    case korean = "ko"

    var id: String { rawValue }

    var localizationKey: String {
        switch self {
        case .system: return "lang_system"
        case .english: return "lang_en"
        case .korean: return "lang_ko"
        }
    }

    /// API `language` parameter (nil = auto-detect on server).
    var apiCode: String? {
        switch self {
        case .system: return nil
        case .english: return "en"
        case .korean: return "ko"
        }
    }
}
