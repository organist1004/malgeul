import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

struct HistoryView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var history: HistoryStore

    @State private var confirmClear = false
    @State private var showLogSendDialog = false
    @State private var retryingID: UUID?

    private var pendingRecords: [TranscriptionRecord] {
        history.records.filter { $0.status == .queued || $0.status == .uploading || $0.status == .transcribing }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    queueCard
                    historySection
                    HStack(alignment: .center) {
                        Text(settings.saveHistoryLocally ? settings.t("history_keep_note") : settings.t("history_disabled_note"))
                            .font(.caption)
                            .foregroundColor(BrandTheme.muted)
                        Spacer()
                        Button(settings.t("btn_send_log")) {
                            showLogSendDialog = true
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundColor(BrandTheme.accentText)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .background(BrandTheme.surface.ignoresSafeArea())
            .navigationTitle(settings.t("tab_history"))
            .toolbar {
                if !history.records.isEmpty {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button(settings.t("history_delete_all")) {
                            confirmClear = true
                        }
                        .foregroundColor(BrandTheme.errorFG)
                    }
                }
            }
            .confirmationDialog(
                settings.t("history_delete_confirm_title"),
                isPresented: $confirmClear,
                titleVisibility: .visible
            ) {
                Button(settings.t("action_delete"), role: .destructive) {
                    history.clearAll()
                }
                Button(settings.t("action_cancel"), role: .cancel) {}
            } message: {
                Text(settings.t("history_delete_confirm_body"))
            }
            .logSendDialog(isPresented: $showLogSendDialog)
        }
    }

    private var queueCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(settings.t("history_queue_title"))
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(BrandTheme.ink)
                Spacer()
                StatusBadge(
                    text: "\(pendingRecords.count)",
                    tone: pendingRecords.isEmpty ? .queued : .active
                )
            }
            if pendingRecords.isEmpty {
                Text(settings.t("history_queue_empty"))
                    .font(.footnote)
                    .foregroundColor(BrandTheme.muted)
            } else {
                ForEach(pendingRecords) { item in
                    HStack {
                        Text(item.model.shortName + " · " + item.formattedDuration)
                            .font(.footnote)
                            .foregroundColor(BrandTheme.ink)
                        Spacer()
                        ProgressView()
                    }
                }
            }
        }
        .padding(16)
        .background(
            RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                .fill(BrandTheme.surfaceCard)
                .overlay(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                        .stroke(BrandTheme.border, lineWidth: 1)
                )
        )
    }

    private var historySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(settings.t("history_list_title"))
                .font(.subheadline.weight(.semibold))
                .foregroundColor(BrandTheme.ink)

            if history.records.isEmpty {
                Text(settings.t("history_empty"))
                    .font(.footnote)
                    .foregroundColor(BrandTheme.muted)
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                            .fill(BrandTheme.surfaceCard)
                            .overlay(
                                RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                                    .stroke(BrandTheme.border, lineWidth: 1)
                            )
                    )
            } else {
                ForEach(history.records) { record in
                    recordCard(record)
                }
            }
        }
    }

    private func recordCard(_ record: TranscriptionRecord) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(formattedDate(record.createdAt))
                    .font(.caption.monospaced())
                    .foregroundColor(BrandTheme.muted)
                Text("· \(record.model.shortName) · \(record.formattedDuration)")
                    .font(.caption)
                    .foregroundColor(BrandTheme.muted)
                Spacer()
                StatusBadge(
                    text: statusText(record.status),
                    tone: badgeTone(record.status)
                )
            }

            if !record.text.isEmpty {
                Text(record.text)
                    .font(.body)
                    .foregroundColor(BrandTheme.ink)
            } else if record.isDiscarded {
                Text(settings.t("discarded_text"))
                    .font(.caption)
                    .foregroundColor(BrandTheme.muted)
            } else if let err = record.errorMessage {
                Text(err)
                    .font(.caption)
                    .foregroundColor(BrandTheme.errorFG)
            }

            HStack(spacing: 12) {
                if !record.text.isEmpty {
                    Button {
                        #if canImport(UIKit)
                        UIPasteboard.general.string = record.text
                        #endif
                    } label: {
                        Label(settings.t("copy_text"), systemImage: "doc.on.doc")
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundColor(BrandTheme.accentText)

                    ShareLink(item: record.text) {
                        Label(settings.t("share_text"), systemImage: "square.and.arrow.up")
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundColor(BrandTheme.ink)
                }

                if (record.status == .failed || record.status == .queued), history.audioURL(for: record) != nil {
                    Button {
                        retry(record)
                    } label: {
                        if retryingID == record.id {
                            ProgressView()
                        } else {
                            Label(settings.t("retry_transcription"), systemImage: "arrow.clockwise")
                                .font(.caption.weight(.semibold))
                        }
                    }
                    .foregroundColor(BrandTheme.accentText)
                    .disabled(retryingID != nil)
                }

                Spacer()

                Button(role: .destructive) {
                    history.delete(record)
                } label: {
                    Image(systemName: "trash")
                        .font(.caption)
                }
                .foregroundColor(BrandTheme.muted)
            }
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                .fill(BrandTheme.surfaceCard)
                .overlay(
                    RoundedRectangle(cornerRadius: BrandTheme.radiusPanel)
                        .stroke(BrandTheme.border, lineWidth: 1)
                )
        )
    }

    private func retry(_ record: TranscriptionRecord) {
        guard let audioURL = history.audioURL(for: record) else { return }
        retryingID = record.id
        var updating = record
        updating.status = .uploading
        updating.errorMessage = nil
        history.upsert(updating, persistToDisk: settings.saveHistoryLocally)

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
                    onProgress: { _ in }
                )
                await MainActor.run {
                    var done = record
                    done.text = text
                    done.status = .completed
                    done.errorMessage = nil
                    history.upsert(done, persistToDisk: settings.saveHistoryLocally)
                    history.removeAudioAfterSuccess(for: done.id, persistToDisk: settings.saveHistoryLocally)
                    retryingID = nil
                }
            } catch let tErr as TranscriptionError {
                await MainActor.run {
                    var failed = record
                    failed.status = .failed
                    failed.errorMessage = tErr.localizedMessage(language: settings.selectedLanguage)
                    history.upsert(failed, persistToDisk: settings.saveHistoryLocally)
                    retryingID = nil
                }
            } catch {
                await MainActor.run {
                    var failed = record
                    failed.status = .failed
                    failed.errorMessage = settings.tf("err_network", error.localizedDescription)
                    history.upsert(failed, persistToDisk: settings.saveHistoryLocally)
                    retryingID = nil
                }
            }
        }
    }

    private func formattedDate(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.dateFormat = "MM-dd HH:mm"
        return formatter.string(from: date)
    }

    private func statusText(_ st: TranscriptionStatus) -> String {
        switch st {
        case .queued: return settings.t("status_idle")
        case .uploading: return settings.t("status_uploading")
        case .transcribing: return settings.t("status_transcribing")
        case .completed: return settings.t("status_completed")
        case .failed: return settings.t("status_failed")
        case .cancelled: return settings.t("status_cancelled")
        }
    }

    private func badgeTone(_ st: TranscriptionStatus) -> BadgeTone {
        switch st {
        case .queued, .cancelled: return .queued
        case .uploading, .transcribing: return .active
        case .completed: return .success
        case .failed: return .error
        }
    }
}
