import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

struct DictationView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var history: HistoryStore
    @EnvironmentObject var launchCoordinator: DictationLaunchCoordinator
    @StateObject private var recorder = AudioRecorderService()

    @State private var currentTranscript: String = ""
    @State private var lastRecord: TranscriptionRecord?
    @State private var status: TranscriptionStatus = .queued
    @State private var uploadProgress: Double = 0
    @State private var errorMessage: String?
    @State private var showCopiedToast = false
    @State private var copiedToastKey = "copied_toast"
    @State private var showShareSheet = false

    private var isBusy: Bool {
        status == .uploading || status == .transcribing
    }

    private var serverConfigured: Bool {
        settings.normalizedBaseURL() != nil
    }

    private var pendingQueueCount: Int {
        history.records.filter { $0.status == .queued || $0.status == .uploading || $0.status == .transcribing }.count
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    headerCard
                    scopeBanner
                    recorderCard
                    resultCard
                    recentSection
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .background(BrandTheme.surface.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    HStack(spacing: 8) {
                        RoundedRectangle(cornerRadius: 6)
                            .fill(BrandTheme.brandGradient)
                            .frame(width: 22, height: 22)
                            .overlay(
                                Image(systemName: "waveform")
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundColor(.white)
                            )
                        Text(settings.t("app_name"))
                            .font(.headline)
                            .foregroundColor(BrandTheme.ink)
                    }
                }
            }
            .sheet(isPresented: $showShareSheet) {
                #if canImport(UIKit)
                ShareSheet(items: [currentTranscript])
                #endif
            }
            .onChange(of: launchCoordinator.pendingAutoRecordToken) { token in
                guard token != nil else { return }
                launchCoordinator.consumeAutoRecordToken()
                if !recorder.isRecording && !isBusy {
                    startRecording()
                }
            }
        }
    }

    private var headerCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(settings.t("series_badge"))
                        .font(.caption.weight(.semibold))
                        .foregroundColor(BrandTheme.accentText)
                    Text(settings.t("server_status_title"))
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(BrandTheme.ink)
                }
                Spacer()
                if pendingQueueCount > 0 {
                    StatusBadge(
                        text: settings.tf("queue_badge_count", pendingQueueCount),
                        tone: .active
                    )
                }
                StatusBadge(
                    text: serverConfigured ? settings.t("server_configured_label") : settings.t("server_unconfigured"),
                    tone: serverConfigured ? .success : .warning
                )
            }

            if let url = settings.normalizedBaseURL() {
                Text("\(url.absoluteString) · \(settings.selectedModel.shortName)")
                    .font(.footnote.monospaced())
                    .foregroundColor(BrandTheme.muted)
                    .lineLimit(1)
            } else {
                Text(settings.t("server_hint_setup"))
                    .font(.footnote)
                    .foregroundColor(BrandTheme.muted)
            }

            if !settings.lastRecordingSource.isEmpty {
                Text(settings.tf("last_source_label", settings.lastRecordingSourceDisplay()))
                    .font(.caption)
                    .foregroundColor(BrandTheme.muted)
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private var scopeBanner: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "info.circle.fill")
                .foregroundColor(BrandTheme.accentText)
                .font(.subheadline)
                .padding(.top, 2)
            VStack(alignment: .leading, spacing: 2) {
                Text(settings.t("ios_scope_title"))
                    .font(.caption.weight(.semibold))
                    .foregroundColor(BrandTheme.ink)
                Text(settings.t("ios_scope_body"))
                    .font(.caption)
                    .foregroundColor(BrandTheme.muted)
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                .fill(BrandTheme.accentSoft)
        )
    }

    private var recorderCard: some View {
        VStack(spacing: 14) {
            HStack {
                StatusBadge(text: statusBadgeText, tone: statusBadgeTone)
                Spacer()
                Text(formattedTimer)
                    .font(.system(.title3, design: .monospaced).weight(.semibold))
                    .foregroundColor(BrandTheme.ink)
            }

            WaveformView(
                samples: recorder.waveformSamples,
                isActive: recorder.isRecording || isBusy,
                tint: recorder.isRecording ? BrandTheme.accentAction : BrandTheme.accentText
            )

            if recorder.permissionDenied {
                VStack(spacing: 8) {
                    Text(settings.t("mic_permission_title"))
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(BrandTheme.errorFG)
                    Text(settings.t("mic_permission_body"))
                        .font(.caption)
                        .foregroundColor(BrandTheme.muted)
                        .multilineTextAlignment(.center)
                    Button(settings.t("open_settings")) {
                        #if canImport(UIKit)
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                        #endif
                    }
                    .font(.caption.weight(.semibold))
                    .foregroundColor(BrandTheme.accentText)
                }
                .padding(12)
                .frame(maxWidth: .infinity)
                .background(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                        .fill(BrandTheme.errorBG)
                )
            }

            if isBusy {
                VStack(spacing: 6) {
                    ProgressView(value: status == .uploading ? uploadProgress : 1.0, total: 1.0)
                        .tint(BrandTheme.accentAction)
                    Text(
                        status == .uploading
                        ? settings.tf("upload_progress_label", Int(uploadProgress * 100))
                        : settings.t("transcribing_waiting")
                    )
                    .font(.caption)
                    .foregroundColor(BrandTheme.muted)
                }
            }

            if let errorMessage {
                VStack(alignment: .leading, spacing: 8) {
                    Text(errorMessage)
                        .font(.caption)
                        .foregroundColor(BrandTheme.errorFG)
                    if let lastRecord, history.audioURL(for: lastRecord) != nil {
                        Button {
                            retry(record: lastRecord)
                        } label: {
                            Label(settings.t("retry_transcription"), systemImage: "arrow.clockwise")
                                .font(.caption.weight(.semibold))
                        }
                        .foregroundColor(BrandTheme.accentText)
                    }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                        .fill(BrandTheme.errorBG)
                )
            }

            HStack(spacing: 12) {
                if recorder.isRecording {
                    Button {
                        recorder.cancelRecording()
                        status = .cancelled
                        errorMessage = nil
                    } label: {
                        Label(settings.t("record_cancel"), systemImage: "xmark")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                    }
                    .background(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                            .fill(BrandTheme.surfaceSubtle)
                    )
                    .foregroundColor(BrandTheme.ink)

                    Button {
                        stopAndTranscribe()
                    } label: {
                        Label(settings.t("record_stop_send"), systemImage: "stop.fill")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                    }
                    .background(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                            .fill(BrandTheme.accentAction)
                    )
                    .foregroundColor(.white)
                } else {
                    Button {
                        startRecording()
                    } label: {
                        Label(
                            currentTranscript.isEmpty ? settings.t("record_start") : settings.t("record_again"),
                            systemImage: "mic.fill"
                        )
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                    }
                    .disabled(isBusy)
                    .background(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                            .fill(isBusy ? BrandTheme.border : BrandTheme.accentAction)
                    )
                    .foregroundColor(.white)
                }
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private var resultCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(settings.t("result_title"))
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(BrandTheme.ink)
                Spacer()
                if showCopiedToast {
                    StatusBadge(text: settings.t(copiedToastKey), tone: .success)
                }
            }

            ZStack(alignment: .topLeading) {
                if currentTranscript.isEmpty {
                    Text(settings.t("result_placeholder"))
                        .font(.body)
                        .foregroundColor(BrandTheme.muted)
                        .padding(10)
                }
                TextEditor(text: $currentTranscript)
                    .font(.body)
                    .foregroundColor(BrandTheme.ink)
                    .frame(minHeight: 110)
                    .scrollContentBackground(.hidden)
                    .padding(6)
            }
            .background(
                RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                    .fill(BrandTheme.surfaceSubtle)
                    .overlay(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                            .stroke(BrandTheme.border, lineWidth: 1)
                    )
            )

            HStack(spacing: 10) {
                Button {
                    copyToClipboard(currentTranscript)
                } label: {
                    Label(settings.t("copy_text"), systemImage: "doc.on.doc")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .disabled(currentTranscript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .background(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                        .fill(BrandTheme.accentSoft)
                )
                .foregroundColor(BrandTheme.accentText)

                ShareLink(item: currentTranscript) {
                    Label(settings.t("share_text"), systemImage: "square.and.arrow.up")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .disabled(currentTranscript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .background(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusControl)
                        .fill(BrandTheme.surfaceSubtle)
                )
                .foregroundColor(BrandTheme.ink)
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private var recentSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(settings.t("recent_title"))
                .font(.subheadline.weight(.semibold))
                .foregroundColor(BrandTheme.ink)

            if history.records.isEmpty {
                Text(settings.t("history_empty"))
                    .font(.footnote)
                    .foregroundColor(BrandTheme.muted)
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(cardBackground)
            } else {
                ForEach(history.records.prefix(3)) { record in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text(record.model.shortName + " · " + record.formattedDuration)
                                .font(.caption.weight(.medium))
                                .foregroundColor(BrandTheme.muted)
                            Spacer()
                            StatusBadge(
                                text: statusLabel(record.status),
                                tone: toneForStatus(record.status)
                            )
                        }
                        if !record.text.isEmpty {
                            Text(record.text)
                                .font(.subheadline)
                                .foregroundColor(BrandTheme.ink)
                                .lineLimit(2)
                        } else if let err = record.errorMessage {
                            Text(err)
                                .font(.caption)
                                .foregroundColor(BrandTheme.errorFG)
                                .lineLimit(2)
                        }
                    }
                    .padding(12)
                    .background(cardBackground)
                }
            }
        }
    }

    private var cardBackground: some View {
        RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
            .fill(BrandTheme.surfaceCard)
            .overlay(
                RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                    .stroke(BrandTheme.border, lineWidth: 1)
            )
    }

    private var formattedTimer: String {
        let total = max(0, Int(recorder.elapsedSeconds))
        return String(format: "%02d:%02d", total / 60, total % 60)
    }

    private var statusBadgeText: String {
        if recorder.isRecording { return settings.t("status_recording") }
        return statusLabel(status)
    }

    private var statusBadgeTone: BadgeTone {
        if recorder.isRecording { return .error }
        return toneForStatus(status)
    }

    private func statusLabel(_ st: TranscriptionStatus) -> String {
        switch st {
        case .queued: return settings.t("status_idle")
        case .uploading: return settings.t("status_uploading")
        case .transcribing: return settings.t("status_transcribing")
        case .completed: return settings.t("status_completed")
        case .failed: return settings.t("status_failed")
        case .cancelled: return settings.t("status_cancelled")
        }
    }

    private func toneForStatus(_ st: TranscriptionStatus) -> BadgeTone {
        switch st {
        case .queued, .cancelled: return .queued
        case .uploading, .transcribing: return .active
        case .completed: return .success
        case .failed: return .error
        }
    }

    private func startRecording() {
        errorMessage = nil
        uploadProgress = 0
        Task {
            let started = await recorder.requestPermissionAndStart(
                format: settings.audioFormat,
                preferBluetooth: settings.preferBluetoothMic
            )
            if started {
                settings.lastRecordingSource = recorder.activeInputSource
                status = .queued
            }
        }
    }

    private func stopAndTranscribe() {
        guard let result = recorder.stopRecording() else { return }
        if !result.source.isEmpty {
            settings.lastRecordingSource = result.source
        }
        let recordID = UUID()
        let savedAudioName = history.persistAudio(
            from: result.url,
            id: recordID,
            fileExtension: settings.audioFormat.fileExtension
        )
        try? FileManager.default.removeItem(at: result.url)

        let record = TranscriptionRecord(
            id: recordID,
            createdAt: Date(),
            durationSeconds: result.duration,
            modelRawValue: settings.selectedModel.rawValue,
            languageRawValue: settings.selectedLanguage.rawValue,
            text: "",
            status: .uploading,
            errorMessage: nil,
            audioFilename: savedAudioName,
            audioFormatRawValue: settings.audioFormat.rawValue,
            wordHints: settings.transcribePrompt() ?? ""
        )
        lastRecord = record
        history.upsert(record, persistToDisk: settings.saveHistoryLocally)
        upload(record: record)
    }

    private func retry(record: TranscriptionRecord) {
        var updated = record
        updated.status = .uploading
        updated.errorMessage = nil
        lastRecord = updated
        history.upsert(updated, persistToDisk: settings.saveHistoryLocally)
        upload(record: updated)
    }

    private func upload(record: TranscriptionRecord) {
        guard let audioURL = history.audioURL(for: record) else {
            let msg = settings.t("err_audio_missing")
            errorMessage = msg
            status = .failed
            var failed = record
            failed.status = .failed
            failed.errorMessage = msg
            history.upsert(failed, persistToDisk: settings.saveHistoryLocally)
            return
        }

        errorMessage = nil
        status = .uploading
        uploadProgress = 0

        let baseURL = settings.normalizedBaseURL()
        let requireTailnet = settings.requireTailnet
        let config = settings.apiConfig
        let language = settings.selectedLanguage
        let token = KeychainHelper.readToken()

        Task {
            do {
                let text = try await TranscriptionClient.shared.transcribe(
                    audioURL: audioURL,
                    audioFormat: record.audioFormat,
                    durationSeconds: record.durationSeconds,
                    baseURL: baseURL,
                    requireTailnet: requireTailnet,
                    config: config,
                    model: record.model,
                    language: language,
                    wordHints: record.wordHints,
                    bearerToken: token,
                    onProgress: { fraction in
                        self.uploadProgress = fraction
                        if fraction >= 0.99 {
                            self.status = .transcribing
                        }
                    }
                )
                await MainActor.run {
                    currentTranscript = text
                    SharedDictationBridge.saveLatestTranscript(text)
                    if settings.autoCopyTranscript && PasteboardHelper.copyTemporarily(text) {
                        copiedToastKey = "auto_copied_toast"
                        showCopiedToast = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) {
                            showCopiedToast = false
                        }
                    }
                    status = .completed
                    var done = record
                    done.text = text
                    done.status = .completed
                    done.errorMessage = nil
                    lastRecord = done
                    history.upsert(done, persistToDisk: settings.saveHistoryLocally)
                    history.removeAudioAfterSuccess(for: done.id, persistToDisk: settings.saveHistoryLocally)
                }
            } catch let tErr as TranscriptionError {
                await MainActor.run {
                    let msg = tErr.localizedMessage(language: settings.selectedLanguage)
                    errorMessage = msg
                    status = .failed
                    var failed = record
                    failed.status = .failed
                    failed.errorMessage = msg
                    lastRecord = failed
                    history.upsert(failed, persistToDisk: settings.saveHistoryLocally)
                }
            } catch {
                await MainActor.run {
                    let msg = settings.tf("err_network", error.localizedDescription)
                    errorMessage = msg
                    status = .failed
                    var failed = record
                    failed.status = .failed
                    failed.errorMessage = msg
                    lastRecord = failed
                    history.upsert(failed, persistToDisk: settings.saveHistoryLocally)
                }
            }
        }
    }

    private func copyToClipboard(_ text: String) {
        #if canImport(UIKit)
        UIPasteboard.general.string = text
        #endif
        copiedToastKey = "copied_toast"
        showCopiedToast = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) {
            showCopiedToast = false
        }
    }
}
