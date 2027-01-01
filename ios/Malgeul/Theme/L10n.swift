import Foundation

/// Supports runtime language switching (System Default / English / Korean)
/// using en.lproj and ko.lproj Localizable.strings.
enum L10n {
    static func string(_ key: String, language: AppLanguage) -> String {
        let bundle = bundleFor(language: language)
        return bundle.localizedString(forKey: key, value: key, table: nil)
    }

    static func format(_ key: String, language: AppLanguage, _ args: CVarArg...) -> String {
        let template = string(key, language: language)
        return String(format: template, locale: localeFor(language: language), arguments: args)
    }

    static func localeFor(language: AppLanguage) -> Locale {
        switch language {
        case .system:
            return Locale.current
        case .english:
            return Locale(identifier: "en")
        case .korean:
            return Locale(identifier: "ko")
        }
    }

    static func resolvedLanguageCode(for language: AppLanguage) -> String {
        switch language {
        case .english:
            return "en"
        case .korean:
            return "ko"
        case .system:
            let preferred = Locale.preferredLanguages.first ?? "en"
            return preferred.lowercased().hasPrefix("ko") ? "ko" : "en"
        }
    }

    private static func bundleFor(language: AppLanguage) -> Bundle {
        let code = resolvedLanguageCode(for: language)
        if let path = Bundle.main.path(forResource: code, ofType: "lproj"),
           let localizedBundle = Bundle(path: path) {
            return localizedBundle
        }
        return Bundle.main
    }
}
