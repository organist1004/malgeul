import Foundation

/// Single canonical server URL normalization and Tailscale policy validator.
/// Ported from Android `ServerUrlPolicy.kt` (v1.0.0).
///
/// Allowed hosts when `requireTailnet` is true:
/// - Tailscale CGNAT IPv4 range: 100.64.0.0/10 (100.64.0.0 ~ 100.127.255.255)
/// - MagicDNS names: `*.ts.net` subdomains
enum ServerURLProblem: Equatable {
    case empty
    case malformed
    case notTailnet

    func localizedMessage(language: AppLanguage) -> String {
        switch self {
        case .empty:
            return L10n.string("url_problem_empty", language: language)
        case .malformed:
            return L10n.string("url_problem_malformed", language: language)
        case .notTailnet:
            return L10n.string("url_problem_not_tailnet", language: language)
        }
    }
}

enum ServerURLValidation: Equatable {
    case ok(baseURL: URL)
    case rejected(ServerURLProblem)
}

enum ServerUrlPolicy {
    static let defaultPort = 8000
    static let defaultTranscribePath = "/api/v1/transcribe"
    static let defaultHealthPath = "/api/v1/health"
    static let defaultWordsPath = "/api/v1/words"
    static let apiBasePath = "/api/v1"

    /// Legacy endpoint suffixes stripped when normalizing a pasted full URL back to a base URL.
    private static let endpointSuffixes = [
        defaultTranscribePath,
        defaultHealthPath,
        defaultWordsPath,
        apiBasePath,
        "/api"
    ]

    static func validate(
        raw: String,
        portOverride: Int? = nil,
        requireTailnet: Bool = true
    ) -> ServerURLValidation {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return .rejected(.empty)
        }
        if let portOverride, !(1...65535).contains(portOverride) {
            return .rejected(.malformed)
        }

        let candidate: String
        if trimmed.contains("://") {
            candidate = trimmed
        } else {
            candidate = "http://\(trimmed)"
        }

        guard var components = URLComponents(string: candidate),
              let scheme = components.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = components.host, !host.isEmpty else {
            return .rejected(.malformed)
        }

        if requireTailnet && !isTailnetHost(host) {
            return .rejected(.notTailnet)
        }

        let strippedPath = normalizeBasePath(components.percentEncodedPath)
        components.percentEncodedPath = strippedPath.isEmpty ? "" : strippedPath
        components.query = nil
        components.fragment = nil

        if !hasExplicitPort(in: candidate) {
            if let portOverride {
                components.port = portOverride
            } else if scheme == "http" {
                components.port = defaultPort
            }
        }

        guard let normalized = components.url else {
            return .rejected(.malformed)
        }
        return .ok(baseURL: normalized)
    }

    static func isTailnetHost(_ host: String) -> Bool {
        let normalized = host.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "."))
            .lowercased()
        guard !normalized.isEmpty else { return false }

        if let octets = parseIPv4(normalized) {
            return octets[0] == 100 && (64...127).contains(octets[1])
        }

        // Reject malformed numeric hosts such as "100.999.1.1".
        if let first = normalized.first, first.isNumber {
            return false
        }

        let suffix = ".ts.net"
        return normalized.count > suffix.count && normalized.hasSuffix(suffix)
    }

    static func parsePortOverride(_ raw: String) -> Int? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let value = Int(trimmed), (1...65535).contains(value) else {
            return nil
        }
        return value
    }

    static func normalizeBasePath(_ rawPath: String) -> String {
        var path = rawPath
        while path.hasSuffix("/") {
            path.removeLast()
        }
        for suffix in endpointSuffixes {
            if path == suffix {
                return ""
            }
            if path.hasSuffix(suffix) {
                path = String(path.dropLast(suffix.count))
                while path.hasSuffix("/") {
                    path.removeLast()
                }
                return path
            }
        }
        return path
    }

    private static func hasExplicitPort(in candidate: String) -> Bool {
        guard let schemeRange = candidate.range(of: "://") else { return false }
        let rest = candidate[schemeRange.upperBound...]
        let authorityEnd = rest.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) ?? rest.endIndex
        let authority = rest[..<authorityEnd]
        let hostPort = authority.split(separator: "@").last.map(String.init) ?? String(authority)
        return hostPort.contains(":")
    }

    private static func parseIPv4(_ host: String) -> [Int]? {
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var octets: [Int] = []
        octets.reserveCapacity(4)
        for part in parts {
            guard !part.isEmpty, part.count <= 3, part.allSatisfy({ $0.isASCII && $0.isNumber }),
                  let value = Int(part), (0...255).contains(value) else {
                return nil
            }
            octets.append(value)
        }
        return octets
    }
}
