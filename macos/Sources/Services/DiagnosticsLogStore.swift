import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// Background-only diagnostic & operational log store (Row 136 cross-app standard).
///
/// Rules:
/// - NEVER display diagnostic/operational logs on screen.
/// - Keep only a bounded ring buffer in memory and persist to Application Support in background.
/// - Never store API tokens, passwords, raw audio bytes, or user transcript text.
/// - Exposed only through the explicit "Send log" action:
///   1) Share sheet
///   2) Telegram bot (`@sulhee_log_bot`)
///   3) Email (`mailto:`)
final class DiagnosticsLogStore {
    static let shared = DiagnosticsLogStore()
    static let telegramBotHandle = "@sulhee_log_bot"
    static let telegramBotURL = URL(string: "https://t.me/sulhee_log_bot")!

    private let maxEntries = 50
    private let maxTotalChars = 25_000
    private let queue = DispatchQueue(label: "com.sulhee.malgeul.diagnosticsLog", qos: .utility)
    private var entries: [String] = []
    private let timestampFormatter: ISO8601DateFormatter = {
        let fmt = ISO8601DateFormatter()
        fmt.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fmt
    }()

    private var logFileURL: URL {
        let fm = FileManager.default
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory
        let dir = appSupport.appendingPathComponent("Malgeul", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir.appendingPathComponent("diagnostics_log.txt")
    }

    private init() {
        loadFromDisk()
    }

    func record(category: String, event: String) {
        let sanitizedEvent = event
            .replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
        let ts = timestampFormatter.string(from: Date())
        let line = "\(ts) [\(category)] \(sanitizedEvent)"
        queue.async { [weak self] in
            guard let self else { return }
            self.entries.append(line)
            if self.entries.count > self.maxEntries {
                self.entries.removeFirst(self.entries.count - self.maxEntries)
            }
            self.persistLocked()
        }
    }

    func hasEntries() -> Bool {
        queue.sync { !entries.isEmpty }
    }

    /// Builds a size-bounded diagnostic payload for export (never rendered inline in UI).
    func buildExportPayload(appVersion: String, buildNumber: String) -> String? {
        queue.sync {
            guard !entries.isEmpty else { return nil }
            let deviceInfo: String = {
                #if canImport(UIKit)
                let dev = UIDevice.current
                return "\(dev.model) · iOS \(dev.systemVersion)"
                #else
                let v = ProcessInfo.processInfo.operatingSystemVersion
                return "macOS \(v.majorVersion).\(v.minorVersion).\(v.patchVersion)"
                #endif
            }()

            let header = [
                "Malgeul macOS Diagnostic Log",
                "Version: \(appVersion) (\(buildNumber))",
                "Device: \(deviceInfo)",
                "Target: \(Self.telegramBotHandle)",
                "Entries: \(entries.count)",
                "---"
            ].joined(separator: "\n")

            var working = entries
            var trimmed = 0
            func render() -> String {
                var lines = [header]
                lines.append(contentsOf: working)
                if trimmed > 0 {
                    lines.append("(truncated older entries: \(trimmed) to stay within \(maxTotalChars) chars)")
                }
                return lines.joined(separator: "\n")
            }

            var output = render()
            while output.count > maxTotalChars && working.count > 1 {
                working.removeFirst()
                trimmed += 1
                output = render()
            }
            if output.count > maxTotalChars {
                output = String(output.prefix(maxTotalChars))
            }
            return output
        }
    }

    /// Creates a temporary UTF-8 text file for sharing via macOS Share Sheet.
    func writeExportFile(appVersion: String, buildNumber: String) -> URL? {
        guard let payload = buildExportPayload(appVersion: appVersion, buildNumber: buildNumber) else {
            return nil
        }
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyyMMdd_HHmmss"
        let filename = "malgeul_macos_log_\(formatter.string(from: Date())).txt"
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
        do {
            try payload.write(to: url, atomically: true, encoding: .utf8)
            return url
        } catch {
            return nil
        }
    }

    private func loadFromDisk() {
        queue.sync {
            guard let content = try? String(contentsOf: logFileURL, encoding: .utf8),
                  !content.isEmpty else {
                entries = []
                return
            }
            let lines = content
                .components(separatedBy: .newlines)
                .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            if lines.count > maxEntries {
                entries = Array(lines.suffix(maxEntries))
            } else {
                entries = lines
            }
        }
    }

    private func persistLocked() {
        let text = entries.joined(separator: "\n")
        try? text.write(to: logFileURL, atomically: true, encoding: .utf8)
    }
}
