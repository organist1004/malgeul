import Foundation

enum L10n {
    static func isKorean(language: AppLanguage) -> Bool {
        switch language {
        case .korean: return true
        case .english: return false
        case .system:
            let preferred = Locale.preferredLanguages.first ?? "en"
            return preferred.lowercased().hasPrefix("ko")
        }
    }

    static func localeFor(language: AppLanguage) -> Locale {
        switch language {
        case .korean: return Locale(identifier: "ko")
        case .english: return Locale(identifier: "en")
        case .system: return Locale.autoupdatingCurrent
        }
    }

    private static func bundle(for language: AppLanguage) -> Bundle {
        let code = isKorean(language: language) ? "ko" : "en"
        if let path = Bundle.main.path(forResource: code, ofType: "lproj"),
           let localized = Bundle(path: path) {
            return localized
        }
        return Bundle.main
    }

    static func string(_ key: String, language: AppLanguage) -> String {
        let b = bundle(for: language)
        let value = b.localizedString(forKey: key, value: nil, table: "Localizable")
        if value == key, let fallbackPath = Bundle.main.path(forResource: "en", ofType: "lproj"),
           let fallback = Bundle(path: fallbackPath) {
            return fallback.localizedString(forKey: key, value: key, table: "Localizable")
        }
        return value
    }

    static func format(_ key: String, language: AppLanguage, _ args: CVarArg...) -> String {
        let template = string(key, language: language)
        return String(format: template, locale: localeFor(language: language), arguments: args)
    }
}
