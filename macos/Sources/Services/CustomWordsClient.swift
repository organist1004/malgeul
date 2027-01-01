import Foundation

enum CustomWordsError: Error {
    case invalidURL(ServerURLProblem)
    case malformedEndpoint
    case invalidInput
    case notFound
    case serverHTTP(Int, String)
    case network(Error)
    case decoding(Error)

    func localizedMessage(language: AppLanguage) -> String {
        switch self {
        case .invalidURL(let problem):
            return problem.localizedMessage(language: language)
        case .malformedEndpoint:
            return L10n.string("url_problem_malformed", language: language)
        case .invalidInput:
            return L10n.string("words_err_invalid_input", language: language)
        case .notFound:
            return L10n.string("words_err_not_found", language: language)
        case .serverHTTP(let code, let message):
            let template = L10n.string("err_server_http", language: language)
            return String(format: template, locale: L10n.localeFor(language: language), code, message)
        case .network(let err):
            let template = L10n.string("err_network", language: language)
            return String(format: template, locale: L10n.localeFor(language: language), err.localizedDescription)
        case .decoding:
            return L10n.string("words_err_decode", language: language)
        }
    }
}

/// REST client for the server-shared custom word list (`/api/v1/words`).
/// Always validates the base URL through `ServerUrlPolicy` and never applies
/// corrections locally (server is the single source of truth).
final class CustomWordsClient {
    static let shared = CustomWordsClient()

    private let session: URLSession

    init(session: URLSession = .shared) {
        self.session = session
    }

    func fetchWords(
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws -> CustomWordsPayload {
        let url = try resolveURL(validation: validation, config: config)
        var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
        request.httpMethod = "GET"
        applyAuthHeader(&request, bearerToken: bearerToken)
        return try await perform(request: request)
    }

    func addCorrection(
        from rawFrom: String,
        to rawTo: String,
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws -> CustomWordsPayload {
        guard let from = CustomWordsPayload.cleanAndValidate(rawFrom),
              let to = CustomWordsPayload.cleanAndValidate(rawTo) else {
            throw CustomWordsError.invalidInput
        }
        let url = try resolveURL(validation: validation, config: config)
        var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        applyAuthHeader(&request, bearerToken: bearerToken)
        request.httpBody = try JSONSerialization.data(withJSONObject: ["from": from, "to": to])
        return try await perform(request: request)
    }

    func addHintWord(
        _ rawWord: String,
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws -> CustomWordsPayload {
        guard let word = CustomWordsPayload.cleanAndValidate(rawWord) else {
            throw CustomWordsError.invalidInput
        }
        let url = try resolveURL(validation: validation, config: config)
        var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        applyAuthHeader(&request, bearerToken: bearerToken)
        request.httpBody = try JSONSerialization.data(withJSONObject: ["hint_word": word])
        return try await perform(request: request)
    }

    func deleteCorrection(
        from rawFrom: String,
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws -> CustomWordsPayload {
        guard let from = CustomWordsPayload.cleanAndValidate(rawFrom) else {
            throw CustomWordsError.invalidInput
        }
        guard let base = try? resolveURL(validation: validation, config: config),
              var components = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw CustomWordsError.malformedEndpoint
        }
        components.queryItems = [URLQueryItem(name: "from", value: from)]
        guard let url = components.url else {
            throw CustomWordsError.malformedEndpoint
        }
        var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
        request.httpMethod = "DELETE"
        applyAuthHeader(&request, bearerToken: bearerToken)
        return try await perform(request: request)
    }

    func deleteHintWord(
        _ rawWord: String,
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig,
        bearerToken: String?
    ) async throws -> CustomWordsPayload {
        guard let word = CustomWordsPayload.cleanAndValidate(rawWord) else {
            throw CustomWordsError.invalidInput
        }
        guard let base = try? resolveURL(validation: validation, config: config),
              var components = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw CustomWordsError.malformedEndpoint
        }
        components.queryItems = [URLQueryItem(name: "hint_word", value: word)]
        guard let url = components.url else {
            throw CustomWordsError.malformedEndpoint
        }
        var request = URLRequest(url: url, timeoutInterval: config.healthTimeout)
        request.httpMethod = "DELETE"
        applyAuthHeader(&request, bearerToken: bearerToken)
        return try await perform(request: request)
    }

    private func resolveURL(
        validation: ServerURLValidation,
        config: TranscriptionAPIConfig
    ) throws -> URL {
        switch validation {
        case .rejected(let problem):
            throw CustomWordsError.invalidURL(problem)
        case .ok(let baseURL):
            guard let url = config.wordsURL(baseURL: baseURL) else {
                throw CustomWordsError.malformedEndpoint
            }
            return url
        }
    }

    private func applyAuthHeader(_ request: inout URLRequest, bearerToken: String?) {
        if let token = bearerToken?.trimmingCharacters(in: .whitespacesAndNewlines), !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
    }

    private func perform(request: URLRequest) async throws -> CustomWordsPayload {
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            throw CustomWordsError.network(error)
        }
        guard let http = response as? HTTPURLResponse else {
            throw CustomWordsError.malformedEndpoint
        }
        if http.statusCode == 404 {
            throw CustomWordsError.notFound
        }
        guard (200...299).contains(http.statusCode) else {
            let msg = Self.extractErrorMessage(from: data) ?? HTTPURLResponse.localizedString(forStatusCode: http.statusCode)
            throw CustomWordsError.serverHTTP(http.statusCode, msg)
        }
        do {
            return try JSONDecoder().decode(CustomWordsPayload.self, from: data)
        } catch {
            throw CustomWordsError.decoding(error)
        }
    }

    private static func extractErrorMessage(from data: Data) -> String? {
        guard !data.isEmpty,
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        if let msg = obj["message"] as? String, !msg.isEmpty {
            return msg
        }
        if let err = obj["error"] as? String, !err.isEmpty {
            return err
        }
        return nil
    }
}
