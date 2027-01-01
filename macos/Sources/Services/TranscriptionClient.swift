import Foundation

enum TranscriptionError: LocalizedError {
    case serverNotConfigured
    case tailnetRequired
    case invalidURL
    case audioFileMissing
    case endpointMissing
    case httpError(statusCode: Int, message: String)
    case emptyTranscript
    case noSpeechDetected
    case network(String)

    func localizedMessage(language: AppLanguage) -> String {
        switch self {
        case .serverNotConfigured:
            return L10n.string("url_problem_empty", language: language)
        case .tailnetRequired:
            return L10n.string("url_problem_not_tailnet", language: language)
        case .invalidURL:
            return L10n.string("url_problem_malformed", language: language)
        case .audioFileMissing:
            return L10n.string("err_audio_missing", language: language)
        case .endpointMissing:
            return L10n.string("conn_endpoint_missing", language: language)
        case .httpError(let code, let message):
            return L10n.format("err_server_http", language: language, code, message)
        case .emptyTranscript:
            return L10n.string("err_empty_transcript", language: language)
        case .noSpeechDetected:
            return L10n.string("hud_no_speech", language: language)
        case .network(let detail):
            return L10n.format("err_network", language: language, detail)
        }
    }

    static func fromValidationProblem(_ problem: ServerURLProblem) -> TranscriptionError {
        switch problem {
        case .empty: return .serverNotConfigured
        case .malformed: return .invalidURL
        case .notTailnet: return .tailnetRequired
        }
    }
}

private final class UploadProgressDelegate: NSObject, URLSessionTaskDelegate {
    private let onProgress: (Double) -> Void

    init(onProgress: @escaping (Double) -> Void) {
        self.onProgress = onProgress
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didSendBodyData bytesSent: Int64,
        totalBytesSent: Int64,
        totalBytesExpectedToSend: Int64
    ) {
        guard totalBytesExpectedToSend > 0 else { return }
        let fraction = min(1.0, max(0.0, Double(totalBytesSent) / Double(totalBytesExpectedToSend)))
        DispatchQueue.main.async {
            self.onProgress(fraction)
        }
    }
}

actor TranscriptionClient {
    static let shared = TranscriptionClient()
    private let maxRetries = 1
    private let minProportionalTimeout: TimeInterval = 15.0

    private func validateBaseURL(
        baseURL: URL?,
        requireTailnet: Bool
    ) throws -> URL {
        guard let url = baseURL else {
            throw TranscriptionError.serverNotConfigured
        }
        guard let host = url.host, !host.isEmpty else {
            throw TranscriptionError.invalidURL
        }
        if requireTailnet && !ServerUrlPolicy.isTailnetHost(host) {
            throw TranscriptionError.tailnetRequired
        }
        return url
    }

    func testConnection(
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws {
        switch validation {
        case .rejected(let problem):
            throw TranscriptionError.fromValidationProblem(problem)
        case .ok(let validBase):
            try await testConnection(
                baseURL: validBase,
                requireTailnet: false,
                config: config,
                bearerToken: bearerToken
            )
        }
    }

    func testConnection(
        baseURL: URL?,
        requireTailnet: Bool,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws {
        let validBase = try validateBaseURL(baseURL: baseURL, requireTailnet: requireTailnet)
        guard let primaryURL = config.healthURL(baseURL: validBase) else {
            throw TranscriptionError.invalidURL
        }

        let candidates: [URL] = {
            var list = [primaryURL]
            if let fallback = URL(string: "/v1/models", relativeTo: validBase)?.absoluteURL,
               fallback != primaryURL {
                list.append(fallback)
            }
            return list
        }()

        var lastError: TranscriptionError?
        var sawHealth404 = false
        for url in candidates {
            var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
            request.httpMethod = "GET"
            if let token = bearerToken, !token.isEmpty {
                request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            }
            do {
                let (data, response) = try await URLSession.shared.data(for: request)
                guard let http = response as? HTTPURLResponse else {
                    throw TranscriptionError.network("Invalid HTTP response")
                }
                if (200...299).contains(http.statusCode) {
                    DiagnosticsLogStore.shared.record(category: "health", event: "ok path=\(url.path) status=\(http.statusCode)")
                    return
                }
                if http.statusCode == 404 {
                    if url == primaryURL {
                        sawHealth404 = true
                    }
                    if url != candidates.last {
                        continue
                    }
                    if sawHealth404 {
                        DiagnosticsLogStore.shared.record(category: "health", event: "endpoint_missing status=404")
                        throw TranscriptionError.endpointMissing
                    }
                }
                let snippet = String(data: data.prefix(240), encoding: .utf8) ?? ""
                DiagnosticsLogStore.shared.record(category: "health", event: "http_error status=\(http.statusCode)")
                throw TranscriptionError.httpError(statusCode: http.statusCode, message: snippet)
            } catch let error as TranscriptionError {
                lastError = error
            } catch {
                DiagnosticsLogStore.shared.record(category: "health", event: "network_error \(error.localizedDescription)")
                lastError = .network(error.localizedDescription)
            }
        }
        throw lastError ?? TranscriptionError.network("Unknown error")
    }

    func transcribe(
        audioURL: URL,
        audioFormat: AudioFormatOption,
        durationSeconds: TimeInterval = 0,
        baseURL: URL?,
        requireTailnet: Bool,
        config: TranscriptionAPIConfig,
        model: TranscriptionModel,
        language: AppLanguage,
        wordHints: String,
        bearerToken: String?,
        onProgress: @escaping (Double) -> Void
    ) async throws -> String {
        guard FileManager.default.fileExists(atPath: audioURL.path) else {
            throw TranscriptionError.audioFileMissing
        }
        let validBase = try validateBaseURL(baseURL: baseURL, requireTailnet: requireTailnet)
        guard let endpoint = config.transcribeURL(baseURL: validBase) else {
            throw TranscriptionError.invalidURL
        }

        let audioData = try Data(contentsOf: audioURL)
        let boundary = "Boundary-Malgeul-\(UUID().uuidString)"
        let formattedPrompt = Self.buildPromptField(from: wordHints)

        let body = buildMultipartBody(
            boundary: boundary,
            config: config,
            audioData: audioData,
            filename: "recording.\(audioFormat.fileExtension)",
            mimeType: audioFormat.mimeType,
            model: model,
            language: language,
            prompt: formattedPrompt
        )

        // Match Android proportional timeout: max(15s, duration * 1.5), never exceeding config.requestTimeout ceiling unless longer recording.
        let proportionalTimeout = max(minProportionalTimeout, durationSeconds * 1.5)
        let effectiveTimeout = max(config.requestTimeout, proportionalTimeout)

        var request = URLRequest(url: endpoint, timeoutInterval: effectiveTimeout)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token = bearerToken, !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }

        var attempt = 0
        while true {
            DiagnosticsLogStore.shared.record(
                category: "transcribe",
                event: "attempt=\(attempt + 1) model=\(model.rawValue) format=\(audioFormat.rawValue) bytes=\(audioData.count)"
            )
            let delegate = UploadProgressDelegate(onProgress: onProgress)
            let session = URLSession(configuration: .default, delegate: delegate, delegateQueue: nil)
            defer { session.finishTasksAndInvalidate() }

            do {
                let (data, response) = try await session.upload(for: request, from: body)
                guard let http = response as? HTTPURLResponse else {
                    throw TranscriptionError.network("Invalid HTTP response")
                }
                guard (200...299).contains(http.statusCode) else {
                    let message = extractErrorMessage(from: data)
                    DiagnosticsLogStore.shared.record(category: "transcribe", event: "http_error status=\(http.statusCode) attempt=\(attempt + 1)")
                    if http.statusCode >= 500 && attempt < maxRetries {
                        attempt += 1
                        continue
                    }
                    throw TranscriptionError.httpError(statusCode: http.statusCode, message: message)
                }
                let parsed = parseTranscriptResult(from: data)
                if let prob = parsed.noSpeechProb, prob >= 0.85 {
                    DiagnosticsLogStore.shared.record(
                        category: "transcribe",
                        event: String(format: "no_speech_rejected prob=%.2f", prob)
                    )
                    throw TranscriptionError.noSpeechDetected
                }
                let text = parsed.text
                guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                    DiagnosticsLogStore.shared.record(category: "transcribe", event: "empty_transcript")
                    throw TranscriptionError.emptyTranscript
                }
                DiagnosticsLogStore.shared.record(category: "transcribe", event: "success chars=\(text.count) attempt=\(attempt + 1)")
                return text
            } catch let error as TranscriptionError {
                throw error
            } catch {
                DiagnosticsLogStore.shared.record(category: "transcribe", event: "network_error attempt=\(attempt + 1) \(error.localizedDescription)")
                if attempt < maxRetries {
                    attempt += 1
                    continue
                }
                throw TranscriptionError.network(error.localizedDescription)
            }
        }
    }

    private static func buildPromptField(from rawWordHints: String) -> String? {
        let trimmed = rawWordHints.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.hasPrefix("자주 등장하는 단어:") {
            return trimmed
        }
        let items = AppSettings.parseWordHints(trimmed)
        return AppSettings.buildPrompt(from: items)
    }

    private func buildMultipartBody(
        boundary: String,
        config: TranscriptionAPIConfig,
        audioData: Data,
        filename: String,
        mimeType: String,
        model: TranscriptionModel,
        language: AppLanguage,
        prompt: String?
    ) -> Data {
        var data = Data()
        let lineBreak = "\r\n"

        func appendField(name: String, value: String) {
            data.append(Data("--\(boundary)\(lineBreak)".utf8))
            data.append(Data("Content-Disposition: form-data; name=\"\(name)\"\(lineBreak)\(lineBreak)".utf8))
            data.append(Data("\(value)\(lineBreak)".utf8))
        }

        appendField(name: config.modelFieldName, value: model.rawValue)

        if let langCode = language.apiCode {
            appendField(name: config.languageFieldName, value: langCode)
        }

        if let prompt, !prompt.isEmpty {
            appendField(name: config.promptFieldName, value: prompt)
        }

        data.append(Data("--\(boundary)\(lineBreak)".utf8))
        data.append(Data("Content-Disposition: form-data; name=\"\(config.fileFieldName)\"; filename=\"\(filename)\"\(lineBreak)".utf8))
        data.append(Data("Content-Type: \(mimeType)\(lineBreak)\(lineBreak)".utf8))
        data.append(audioData)
        data.append(Data("\(lineBreak)--\(boundary)--\(lineBreak)".utf8))
        return data
    }

    private func parseTranscriptResult(from data: Data) -> (text: String, noSpeechProb: Double?) {
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            var prob = object["no_speech_prob"] as? Double
            if prob == nil, let segments = object["segments"] as? [[String: Any]], !segments.isEmpty {
                let probs = segments.compactMap { $0["no_speech_prob"] as? Double }
                if !probs.isEmpty {
                    prob = probs.reduce(0, +) / Double(probs.count)
                }
            }
            for key in ["text", "transcript", "result"] {
                if let value = object[key] as? String {
                    return (value, prob)
                }
            }
        }
        return (String(data: data, encoding: .utf8) ?? "", nil)
    }

    private func extractErrorMessage(from data: Data) -> String {
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            for key in ["detail", "error", "message"] {
                if let value = object[key] as? String {
                    return value
                }
            }
        }
        let raw = String(data: data.prefix(240), encoding: .utf8) ?? ""
        return raw.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
