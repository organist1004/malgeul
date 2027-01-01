import SwiftUI

struct ContentView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var launchCoordinator: DictationLaunchCoordinator

    var body: some View {
        VStack(spacing: 0) {
            UpdateBannerView()
            TabView(selection: $launchCoordinator.selectedTab) {
                DictationView()
                    .tag(0)
                    .tabItem {
                        Label(settings.t("tab_dictation"), systemImage: "mic.fill")
                    }

                HistoryView()
                    .tag(1)
                    .tabItem {
                        Label(settings.t("tab_history"), systemImage: "clock.arrow.circlepath")
                    }

                SettingsView()
                    .tag(2)
                    .tabItem {
                        Label(settings.t("tab_settings"), systemImage: "gearshape.fill")
                    }
            }
            .tint(BrandTheme.accentAction)
        }
        .background(BrandTheme.surface.ignoresSafeArea())
    }
}
