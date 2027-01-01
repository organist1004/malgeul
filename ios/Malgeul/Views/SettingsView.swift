import SwiftUI

struct SettingsView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var updateChecker: UpdateChecker

    @State private var apiTokenInput: String = KeychainHelper.readToken() ?? ""
    @State private var testingConnection = false
    @State private var testMessage: String?
    @State private var testSucceeded: Bool?
    @State private var showAdvancedAPI = false
    @State private var showLogSendDialog = false
    @State private var newWordHintInput = ""

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.1.4"
    }

    private var buildNumber: String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "9"
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(settings.t("settings_server_placeholder"), text: $settings.serverAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .font(.body.monospaced())

                    Toggle(settings.t("settings_tailnet_only"), isOn: $settings.requireTailnet)
                        .tint(BrandTheme.accentAction)

                    Button {
                        runConnectionTest()
                    } label: {
                        HStack {
                            Text(settings.t("settings_test_connection"))
                            Spacer()
                            if testingConnection {
                                ProgressView()
                            } else if let ok = testSucceeded {
                                Image(systemName: ok ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                                    .foregroundColor(ok ? BrandTheme.successFG : BrandTheme.errorFG)
                            }
                        }
                    }
                    .disabled(testingConnection)
                    .foregroundColor(BrandTheme.accentText)

                    if let testMessage {
                        Text(testMessage)
                            .font(.caption)
                            .foregroundColor(testSucceeded == true ? BrandTheme.successFG : BrandTheme.errorFG)
                    }
                } header: {
                    Text(settings.t("settings_server_section"))
                } footer: {
                    Text(settings.t("settings_server_help"))
                }

                Section {
                    SecureField(settings.t("settings_auth_placeholder"), text: $apiTokenInput)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .onChange(of: apiTokenInput) { newValue in
                            KeychainHelper.saveToken(newValue)
                        }
                } header: {
                    Text(settings.t("settings_auth_section"))
                } footer: {
                    Text(settings.t("settings_auth_help"))
                }

                Section(settings.t("settings_model_section")) {
                    Picker(settings.t("settings_model_section"), selection: $settings.selectedModel) {
                        ForEach(TranscriptionModel.allCases) { model in
                            Text(settings.t(model.localizationKey)).tag(model)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }

                Section(settings.t("settings_language_section")) {
                    Picker(settings.t("settings_language_section"), selection: $settings.selectedLanguage) {
                        ForEach(AppLanguage.allCases) { lang in
                            Text(settings.t(lang.localizationKey)).tag(lang)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }

                Section {
                    Picker(settings.t("settings_audio_section"), selection: $settings.audioFormat) {
                        ForEach(AudioFormatOption.allCases) { fmt in
                            Text(settings.t(fmt.localizationKey)).tag(fmt)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()

                    Toggle(settings.t("sw_bluetooth_mic"), isOn: $settings.preferBluetoothMic)
                        .tint(BrandTheme.accentAction)

                    LabeledContent(settings.t("last_source_title")) {
                        Text(settings.lastRecordingSourceDisplay())
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                    }
                } header: {
                    Text(settings.t("settings_audio_section"))
                } footer: {
                    Text(settings.t("settings_audio_help"))
                }

                Section {
                    HStack(spacing: 8) {
                        TextField(settings.t("settings_hints_placeholder"), text: $newWordHintInput)
                            .autocorrectionDisabled()
                            .submitLabel(.done)
                            .onSubmit {
                                addWordHintFromInput()
                            }
                        Button(settings.t("settings_hints_add")) {
                            addWordHintFromInput()
                        }
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(
                            newWordHintInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                ? BrandTheme.surfaceSubtle
                                : BrandTheme.accentAction
                        )
                        .foregroundColor(
                            newWordHintInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                ? BrandTheme.muted
                                : .white
                        )
                        .clipShape(RoundedRectangle(cornerRadius: BrandTheme.radiusControl))
                        .disabled(newWordHintInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }

                    if settings.wordHintItems.isEmpty {
                        Text(settings.t("settings_hints_empty"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                    } else {
                        ForEach(settings.wordHintItems, id: \.self) { term in
                            HStack(spacing: 8) {
                                Text(term)
                                    .font(.subheadline)
                                    .foregroundColor(BrandTheme.ink)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 4)
                                    .background(BrandTheme.accentSoft)
                                    .clipShape(Capsule())
                                Spacer()
                                Button {
                                    settings.removeWordHint(term)
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .foregroundColor(BrandTheme.muted)
                                        .imageScale(.medium)
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(settings.tf("settings_hints_remove_label", term))
                            }
                            .padding(.vertical, 2)
                        }
                    }
                } header: {
                    HStack {
                        Text(settings.t("settings_hints_section"))
                        Spacer()
                        if !settings.wordHintItems.isEmpty {
                            Text("\(settings.wordHintItems.count)")
                                .font(.caption2.weight(.semibold).monospacedDigit())
                                .foregroundColor(BrandTheme.accentText)
                        }
                    }
                } footer: {
                    Text(settings.t("settings_hints_help"))
                }

                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(settings.t("settings_keyboard_guide_title"))
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(BrandTheme.ink)
                        Text(settings.t("settings_keyboard_guide_body"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                        Text(settings.t("settings_shortcuts_guide_title"))
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(BrandTheme.ink)
                            .padding(.top, 4)
                        Text(settings.t("settings_shortcuts_guide_body"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                        Text(settings.t("settings_control_center_guide_title"))
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(BrandTheme.ink)
                            .padding(.top, 4)
                        Text(settings.t("settings_control_center_guide_body"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                    }
                    .padding(.vertical, 2)
                    Toggle(settings.t("settings_auto_copy_toggle"), isOn: $settings.autoCopyTranscript)
                        .tint(BrandTheme.accentAction)
                    Text(settings.t("settings_auto_copy_help"))
                        .font(.caption)
                        .foregroundColor(BrandTheme.muted)
                } header: {
                    Text(settings.t("settings_ios_integration_section"))
                }

                Section(settings.t("settings_history_section")) {
                    Toggle(settings.t("settings_save_history"), isOn: $settings.saveHistoryLocally)
                        .tint(BrandTheme.accentAction)
                }

                Section {
                    Button {
                        showLogSendDialog = true
                    } label: {
                        Label(settings.t("btn_send_log"), systemImage: "paperplane")
                    }
                    .foregroundColor(BrandTheme.accentText)
                } header: {
                    Text(settings.t("settings_diagnostics_section"))
                } footer: {
                    Text(settings.t("settings_diagnostics_help"))
                }

                Section(settings.t("settings_advanced_section")) {
                    DisclosureGroup(isExpanded: $showAdvancedAPI) {
                        LabeledContent(settings.t("settings_port_label")) {
                            TextField("8000", text: $settings.serverPortOverride)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                                .font(.footnote.monospaced())
                        }
                        LabeledContent(settings.t("settings_endpoint_label")) {
                            TextField("/api/v1/transcribe", text: $settings.transcribePath)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .multilineTextAlignment(.trailing)
                                .font(.footnote.monospaced())
                        }
                        LabeledContent(settings.t("settings_health_label")) {
                            TextField("/api/v1/health", text: $settings.healthPath)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .multilineTextAlignment(.trailing)
                                .font(.footnote.monospaced())
                        }
                        LabeledContent(settings.t("settings_file_field_label")) {
                            TextField("file", text: $settings.fileFieldName)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .multilineTextAlignment(.trailing)
                                .font(.footnote.monospaced())
                        }
                        Button(settings.t("settings_reset_api")) {
                            settings.resetAPIDefaults()
                        }
                        .foregroundColor(BrandTheme.accentText)
                    } label: {
                        Text(settings.t("settings_advanced_section"))
                            .font(.subheadline)
                    }
                }

                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text(settings.t("app_name"))
                                .font(.headline)
                            Spacer()
                            StatusBadge(text: settings.t("about_license"), tone: .active)
                        }
                        Text(settings.tf("about_version", appVersion, buildNumber))
                            .font(.caption.monospaced())
                            .foregroundColor(BrandTheme.muted)

                        Button {
                            Task {
                                await updateChecker.checkNow(isManual: true)
                            }
                        } label: {
                            HStack {
                                Text(settings.t("btn_check_updates"))
                                Spacer()
                                if updateChecker.isChecking {
                                    ProgressView()
                                }
                            }
                        }
                        .disabled(updateChecker.isChecking)
                        .foregroundColor(BrandTheme.accentText)
                        .padding(.top, 2)

                        if let key = updateChecker.lastStatusMessageKey {
                            Text(
                                updateChecker.lastStatusVersion.map { settings.tf(key, $0) }
                                    ?? settings.t(key)
                            )
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                        }

                        Text(settings.t("about_privacy"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                            .padding(.top, 2)
                        Text(settings.t("about_team"))
                            .font(.caption.weight(.medium))
                            .foregroundColor(BrandTheme.accentText)
                    }
                    .padding(.vertical, 4)
                } header: {
                    Text(settings.t("settings_about_section"))
                }
            }
            .scrollContentBackground(.hidden)
            .background(BrandTheme.surface.ignoresSafeArea())
            .navigationTitle(settings.t("tab_settings"))
            .logSendDialog(isPresented: $showLogSendDialog)
        }
    }

    private func addWordHintFromInput() {
        let raw = newWordHintInput
        guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        settings.addWordHint(raw)
        newWordHintInput = ""
    }

    private func runConnectionTest() {
        testingConnection = true
        testMessage = nil
        testSucceeded = nil

        let validation = settings.validateServerURL()
        let config = settings.apiConfig
        let token = KeychainHelper.readToken()

        Task {
            do {
                try await TranscriptionClient.shared.testConnection(
                    validation: validation,
                    config: config,
                    bearerToken: token
                )
                await MainActor.run {
                    testSucceeded = true
                    testMessage = settings.t("settings_test_ok")
                    testingConnection = false
                }
            } catch let tErr as TranscriptionError {
                await MainActor.run {
                    testSucceeded = false
                    testMessage = settings.tf("settings_test_fail", tErr.localizedMessage(language: settings.selectedLanguage))
                    testingConnection = false
                }
            } catch {
                await MainActor.run {
                    testSucceeded = false
                    testMessage = settings.tf("settings_test_fail", error.localizedDescription)
                    testingConnection = false
                }
            }
        }
    }
}
