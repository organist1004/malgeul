import Foundation
import Combine

/// Static JSON update & urgent notice manifest (Row 126 cross-app standard).
/// Compatible with `https://organist.kr/updates/malgeul.json` without breaking Android entries.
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
    let reason: String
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
        if korean {
            return !titleKo.isEmpty ? titleKo : titleEn
        }
        return !titleEn.isEmpty ? titleEn : titleKo
    }

    func summary(korean: Bool) -> String {
        if korean {
            return !summaryKo.isEmpty ? summaryKo : summaryEn
        }
        return !summaryEn.isEmpty ? summaryEn : summaryKo
    }

    static func seenKey(noticeId: String, platformBuild: Int) -> String {
        "\(noticeId)::\(platformBuild)"
    }
}

/// Reusable iOS update & notice checker (Row 126 standard).
///
/// Strictly NO background periodic timers:
/// - `checkOnLaunchIfDue` runs at app launch (throttled to 24h)
/// - `checkNow` runs from the explicit Settings button
@MainActor
final class UpdateChecker: ObservableObject {
    static let shared = UpdateChecker()
    static let manifestURL = URL(string: "https://organist.kr/updates/malgeul.json")!
    static let platformKey = "ios"
    static let autoCheckIntervalSeconds: TimeInterval = 24 * 60 * 60

    @Published private(set) var activeDecision: UpdateDecision?
    @Published private(set) var isChecking = false
    @Published private(set) var lastStatusMessageKey: String?
    @Published private(set) var lastStatusVersion: String?

    private enum Keys {
        static let lastCheckTimestamp = "malgeul.update.lastCheckTimestamp"
        static let seenNoticeKeys = "malgeul.update.seenNoticeKeys"
    }

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.1.4"
    }

    var currentBuild: Int {
        let raw = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "9"
        return Int(raw) ?? 7
    }

    func isLaunchCheckDue(now: Date = Date()) -> Bool {
        let last = defaults.double(forKey: Keys.lastCheckTimestamp)
        guard last > 0 else { return true }
        return now.timeIntervalSince1970 - last >= Self.autoCheckIntervalSeconds
    }

    func checkOnLaunchIfDue() {
        guard isLaunchCheckDue() else { return }
        Task {
            await checkNow(isManual: false)
        }
    }

    func checkNow(isManual: Bool = true) async {
        guard !isChecking else { return }
        isChecking = true
        if isManual {
            lastStatusMessageKey = "update_checking"
            lastStatusVersion = nil
        }
        defer { isChecking = false }

        do {
            var request = URLRequest(url: Self.manifestURL, timeoutInterval: 10)
            request.httpMethod = "GET"
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                let code = (response as? HTTPURLResponse)?.statusCode ?? -1
                DiagnosticsLogStore.shared.record(category: "update", event: "fetch_failed http=\(code)")
                if isManual {
                    lastStatusMessageKey = "update_check_failed"
                }
                return
            }

            defaults.set(Date().timeIntervalSince1970, forKey: Keys.lastCheckTimestamp)
            let manifest = try JSONDecoder().decode(UpdateManifest.self, from: data)
            let decision = evaluate(manifest: manifest, currentVersion: currentVersion, currentBuild: currentBuild, now: Date(), ignoreSeen: isManual)
            DiagnosticsLogStore.shared.record(category: "update", event: "evaluated reason=\(decision.reason) show=\(decision.shouldShow)")

            if decision.shouldShow {
                activeDecision = decision
                lastStatusMessageKey = decision.isUrgent ? "update_urgent_status" : "update_available_status"
                lastStatusVersion = decision.latestVersion
            } else {
                if decision.reason == "up_to_date" || decision.reason == "expired" {
                    activeDecision = nil
                }
                if isManual {
                    lastStatusMessageKey = "update_up_to_date"
                    lastStatusVersion = nil
                }
            }
        } catch {
            DiagnosticsLogStore.shared.record(category: "update", event: "fetch_error \(error.localizedDescription)")
            if isManual {
                lastStatusMessageKey = "update_check_failed"
            }
        }
    }

    func dismissActiveBanner() {
        guard let decision = activeDecision else { return }
        markSeen(noticeId: decision.noticeId, platformBuild: decision.platformBuild)
        activeDecision = nil
    }

    private func isSeen(noticeId: String, platformBuild: Int) -> Bool {
        let list = defaults.stringArray(forKey: Keys.seenNoticeKeys) ?? []
        return list.contains(UpdateDecision.seenKey(noticeId: noticeId, platformBuild: platformBuild))
    }

    private func markSeen(noticeId: String, platformBuild: Int) {
        var list = Set(defaults.stringArray(forKey: Keys.seenNoticeKeys) ?? [])
        list.insert(UpdateDecision.seenKey(noticeId: noticeId, platformBuild: platformBuild))
        defaults.set(Array(list), forKey: Keys.seenNoticeKeys)
    }

    private func evaluate(
        manifest: UpdateManifest,
        currentVersion: String,
        currentBuild: Int,
        now: Date,
        ignoreSeen: Bool
    ) -> UpdateDecision {
        let noticeId = manifest.noticeId ?? ""
        let type = (manifest.type ?? "release").lowercased()
        let rawUrgent = (manifest.severity ?? "normal").lowercased() == "urgent"
        let titleKo = manifest.titleKo ?? ""
        let titleEn = manifest.titleEn ?? ""
        let summaryKo = manifest.summaryKo ?? ""
        let summaryEn = manifest.summaryEn ?? ""
        let notesURL = manifest.notesURL ?? ""

        // If `platforms.ios` is absent, stay silent without breaking Android-only manifests.
        guard let platform = manifest.platforms?[Self.platformKey] else {
            return UpdateDecision(
                shouldShow: false,
                reason: "no_platform",
                isUrgent: rawUrgent,
                noticeId: noticeId,
                platformBuild: 0,
                titleKo: titleKo,
                titleEn: titleEn,
                summaryKo: summaryKo,
                summaryEn: summaryEn,
                notesURL: notesURL,
                downloadURL: "",
                latestVersion: ""
            )
        }

        let latestVersion = platform.latestVersion ?? ""
        let latestBuild = platform.latestBuild ?? 0
        let downloadURL = platform.downloadURL ?? ""
        var isUrgent = rawUrgent
        if let minSafe = platform.minSafeVersion, !minSafe.isEmpty,
           Self.compareSemver(currentVersion, minSafe) < 0 {
            isUrgent = true
        }

        if let expiresAt = manifest.expiresAt, !expiresAt.isEmpty {
            let parser = ISO8601DateFormatter()
            if let expDate = parser.date(from: expiresAt), now >= expDate {
                return UpdateDecision(
                    shouldShow: false,
                    reason: "expired",
                    isUrgent: isUrgent,
                    noticeId: noticeId,
                    platformBuild: latestBuild,
                    titleKo: titleKo,
                    titleEn: titleEn,
                    summaryKo: summaryKo,
                    summaryEn: summaryEn,
                    notesURL: notesURL,
                    downloadURL: downloadURL,
                    latestVersion: latestVersion
                )
            }
        }

        if type == "release" && !latestVersion.isEmpty {
            let cmp = Self.compareSemver(currentVersion, latestVersion)
            if cmp > 0 || (cmp == 0 && (latestBuild <= 0 || currentBuild >= latestBuild)) {
                return UpdateDecision(
                    shouldShow: false,
                    reason: "up_to_date",
                    isUrgent: isUrgent,
                    noticeId: noticeId,
                    platformBuild: latestBuild,
                    titleKo: titleKo,
                    titleEn: titleEn,
                    summaryKo: summaryKo,
                    summaryEn: summaryEn,
                    notesURL: notesURL,
                    downloadURL: downloadURL,
                    latestVersion: latestVersion
                )
            }
        }

        if !ignoreSeen && isSeen(noticeId: noticeId, platformBuild: latestBuild) {
            return UpdateDecision(
                shouldShow: false,
                reason: "already_seen",
                isUrgent: isUrgent,
                noticeId: noticeId,
                platformBuild: latestBuild,
                titleKo: titleKo,
                titleEn: titleEn,
                summaryKo: summaryKo,
                summaryEn: summaryEn,
                notesURL: notesURL,
                downloadURL: downloadURL,
                latestVersion: latestVersion
            )
        }

        return UpdateDecision(
            shouldShow: true,
            reason: "show",
            isUrgent: isUrgent,
            noticeId: noticeId,
            platformBuild: latestBuild,
            titleKo: titleKo,
            titleEn: titleEn,
            summaryKo: summaryKo,
            summaryEn: summaryEn,
            notesURL: notesURL,
            downloadURL: downloadURL,
            latestVersion: latestVersion
        )
    }

    static func compareSemver(_ a: String, _ b: String) -> Int {
        let pa = parseSemverParts(a)
        let pb = parseSemverParts(b)
        let maxLen = max(pa.count, pb.count)
        for i in 0..<maxLen {
            let va = i < pa.count ? pa[i] : 0
            let vb = i < pb.count ? pb[i] : 0
            if va != vb {
                return va < vb ? -1 : 1
            }
        }
        return 0
    }

    private static func parseSemverParts(_ raw: String) -> [Int] {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("v") || s.hasPrefix("V") {
            s.removeFirst()
        }
        if let dash = s.firstIndex(of: "-") {
            s = String(s[..<dash])
        }
        return s.split(separator: ".").map { Int($0.trimmingCharacters(in: .whitespaces)) ?? 0 }
    }
}
