import Foundation

/// Central API contract configuration shared with the Mac transcription server.
///
/// NOTE: The Android v0.9.0 source archive and Cohere server spec document were not
/// stored in Google Drive at v0.1 authoring time. Verify these exact fields against
/// the Android client and Mac server before real-device testing:
/// - `transcribePath`: default `/api/v1/transcribe` (verified against sulhee Mac server)
/// - `healthPath`: default `/api/v1/health` (falls back to `/v1/models` on 404 during connection test)
/// - `fileFieldName`: default `file`
/// - Multipart fields: `model`, optional `language`, optional `prompt` (word hints)
/// - Accepted JSON response keys: `text` (fallback: `transcript`, `result`)
struct TranscriptionAPIConfig: Equatable {
    static let defaultTranscribePath = "/api/v1/transcribe"
    static let defaultHealthPath = "/api/v1/health"
    static let defaultWordsPath = "/api/v1/words"
    static let defaultFileFieldName = "file"

    var transcribePath: String
    var healthPath: String
    var wordsPath: String = defaultWordsPath
    var fileFieldName: String
    var modelFieldName: String = "model"
    var languageFieldName: String = "language"
    var promptFieldName: String = "prompt"
    var requestTimeout: TimeInterval = 120
    var healthTimeout: TimeInterval = 10

    func normalizedPath(_ raw: String, fallback: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let value = trimmed.isEmpty ? fallback : trimmed
        return value.hasPrefix("/") ? value : "/\(value)"
    }

    func transcribeURL(baseURL: URL) -> URL? {
        guard var components = URLComponents(url: baseURL, resolvingAgainstBaseURL: false) else {
            return nil
        }
        let path = normalizedPath(transcribePath, fallback: Self.defaultTranscribePath)
        let basePath = components.path.hasSuffix("/") ? String(components.path.dropLast()) : components.path
        components.path = basePath + path
        return components.url
    }

    func healthURL(baseURL: URL) -> URL? {
        guard var components = URLComponents(url: baseURL, resolvingAgainstBaseURL: false) else {
            return nil
        }
        let path = normalizedPath(healthPath, fallback: Self.defaultHealthPath)
        let basePath = components.path.hasSuffix("/") ? String(components.path.dropLast()) : components.path
        components.path = basePath + path
        return components.url
    }

    func wordsURL(baseURL: URL) -> URL? {
        guard var components = URLComponents(url: baseURL, resolvingAgainstBaseURL: false) else {
            return nil
        }
        let path = normalizedPath(wordsPath, fallback: Self.defaultWordsPath)
        let basePath = components.path.hasSuffix("/") ? String(components.path.dropLast()) : components.path
        components.path = basePath + path
        return components.url
    }
}
