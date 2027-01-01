import Foundation

/// Static JSON update & urgent notice manifest (Row 126 cross-app standard).
/// Reads `platforms.macos` from `https://organist.kr/updates/malgeul.json` without breaking Android/iOS entries.
struct UpdateManifest: Decodable {
    struct PlatformEntry: Decodable {
        let latestVersion: String?
        let latestBuild: Int?
        let minSafeVersion: String?
        let downloadURL: String?
        let sha256: String?

        enum CodingKeys: String, CodingKey {
            case latestVersion = "latest_version"
            case latestBuild = "latest_build"
            case minSafeVersion = "min_safe_version"
            case downloadURL = "download_url"
            case sha256
        }
    }

    let schemaVersion: Int?
    let appId: String?
    let noticeId: String?
    let type: String?
    let expiresAt: String?
    let severity: String?
    let publishedAt: String?
    let titleKo: String?
    let titleEn: String?
    let summaryKo: String?
    let summaryEn: String?
    let notesURL: String?
    let platforms: [String: PlatformEntry]?

    enum CodingKeys: String, CodingKey {
        case schemaVersion = "schema_version"
        case appId = "app_id"
        case noticeId = "notice_id"
        case type
        case expiresAt = "expires_at"
        case severity
        case publishedAt = "published_at"
        case titleKo = "title_ko"
        case titleEn = "title_en"
        case summaryKo = "summary_ko"
        case summaryEn = "summary_en"
        case notesURL = "notes_url"
        case platforms
    }
}

struct UpdateDecision: Equatable {
    let shouldShow: Bool
    let isUrgent: Bool
    let noticeId: String
    let platformBuild: Int
    let titleKo: String
    let titleEn: String
    let summaryKo: String
    let summaryEn: String
    let notesURL: String
    let downloadURL: String
    let latestVersion: String

    func title(korean: Bool) -> String {
        korean ? (!titleKo.isEmpty ? titleKo : titleEn) : (!titleEn.isEmpty ? titleEn : titleKo)
    }

    func summary(korean: Bool) -> String {
        korean ? (!summaryKo.isEmpty ? summaryKo : summaryEn) : (!summaryEn.isEmpty ? summaryEn : summaryKo)
    }

    static func seenKey(noticeId: String, platformBuild: Int) -> String {
        "\(noticeId)::\(platformBuild)"
    }
}

extension Notification.Name {
    static let malgeulUpdateChanged = Notification.Name("com.sulhee.malgeul.macos.updateChanged")
}

/// On-launch 24h throttled update & urgent notice checker (no periodic background timers).
final class UpdateChecker {
    static let shared = UpdateChecker()
    static let manifestURL = URL(string: "https://organist.kr/updates/malgeul.json")!
    private static let checkInterval: TimeInterval = 24 * 60 * 60

    private enum Keys {
        static let lastCheck = "malgeul.updates.lastCheck"
        static let lastSeenKey = "malgeul.updates.lastSeenKey"
    }

    private(set) var activeDecision: UpdateDecision?
    private let defaults = UserDefaults.standard

    var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
    }

    var currentBuild: Int {
        let raw = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "9"
        return Int(raw) ?? 1
    }

    private init() {}

    func checkOnLaunchIfDue() {
        let now = Date().timeIntervalSince1970
        let last = defaults.double(forKey: Keys.lastCheck)
        if last > 0, (now - last) < Self.checkInterval {
            return
        }
        checkNow(forceShow: false)
    }

    func checkNow(forceShow: Bool, completion: ((UpdateDecision?) -> Void)? = nil) {
        defaults.set(Date().timeIntervalSince1970, forKey: Keys.lastCheck)
        var req = URLRequest(url: Self.manifestURL)
        req.timeoutInterval = 8
        req.cachePolicy = .reloadIgnoringLocalCacheData

        URLSession.shared.dataTask(with: req) { [weak self] data, response, error in
            guard let self else { return }
            if let error {
                DiagnosticsLogStore.shared.record(category: "update", event: "check_failed err=\(error.localizedDescription)")
                DispatchQueue.main.async { completion?(nil) }
                return
            }
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode),
                  let data,
                  let manifest = try? JSONDecoder().decode(UpdateManifest.self, from: data) else {
                DiagnosticsLogStore.shared.record(category: "update", event: "invalid_manifest")
                DispatchQueue.main.async { completion?(nil) }
                return
            }
            let decision = self.evaluate(manifest: manifest, forceShow: forceShow)
            DispatchQueue.main.async {
                self.activeDecision = decision?.shouldShow == true ? decision : nil
                NotificationCenter.default.post(name: .malgeulUpdateChanged, object: nil)
                completion?(self.activeDecision)
            }
        }.resume()
    }

    func dismissCurrentNotice() {
        guard let decision = activeDecision else { return }
        defaults.set(
            UpdateDecision.seenKey(noticeId: decision.noticeId, platformBuild: decision.platformBuild),
            forKey: Keys.lastSeenKey
        )
        activeDecision = nil
        NotificationCenter.default.post(name: .malgeulUpdateChanged, object: nil)
    }

    private func evaluate(manifest: UpdateManifest, forceShow: Bool) -> UpdateDecision? {
        if let exp = manifest.expiresAt, let expDate = ISO8601DateFormatter().date(from: exp), expDate < Date() {
            return nil
        }
        guard let mac = manifest.platforms?["macos"] else {
            return nil
        }
        let remoteBuild = mac.latestBuild ?? 0
        let remoteVersion = mac.latestVersion ?? ""
        let isUrgent = (manifest.severity?.lowercased() == "urgent") || (manifest.type?.lowercased() == "urgent")
        let hasNewer = remoteBuild > currentBuild || (!remoteVersion.isEmpty && remoteVersion != currentVersion && compareVersions(remoteVersion, currentVersion) > 0)
        guard hasNewer || isUrgent else { return nil }

        let noticeId = manifest.noticeId ?? "\(remoteVersion)-\(remoteBuild)"
        let seenKey = UpdateDecision.seenKey(noticeId: noticeId, platformBuild: remoteBuild)
        if !forceShow && !isUrgent && defaults.string(forKey: Keys.lastSeenKey) == seenKey {
            return nil
        }
        return UpdateDecision(
            shouldShow: true,
            isUrgent: isUrgent,
            noticeId: noticeId,
            platformBuild: remoteBuild,
            titleKo: manifest.titleKo ?? "",
            titleEn: manifest.titleEn ?? "",
            summaryKo: manifest.summaryKo ?? "",
            summaryEn: manifest.summaryEn ?? "",
            notesURL: manifest.notesURL ?? "",
            downloadURL: mac.downloadURL ?? "",
            latestVersion: remoteVersion
        )
    }

    private func compareVersions(_ a: String, _ b: String) -> Int {
        let pa = a.split(separator: ".").compactMap { Int($0) }
        let pb = b.split(separator: ".").compactMap { Int($0) }
        let count = max(pa.count, pb.count)
        for i in 0..<count {
            let va = i < pa.count ? pa[i] : 0
            let vb = i < pb.count ? pb[i] : 0
            if va != vb { return va < vb ? -1 : 1 }
        }
        return 0
    }
}
