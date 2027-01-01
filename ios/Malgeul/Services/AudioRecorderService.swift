import Foundation
import AVFoundation
import Combine

@MainActor
final class AudioRecorderService: ObservableObject {
    @Published private(set) var isRecording = false
    @Published private(set) var elapsedSeconds: TimeInterval = 0
    @Published private(set) var waveformSamples: [CGFloat] = Array(repeating: 0.08, count: 28)
    @Published private(set) var permissionDenied = false
    @Published private(set) var currentFileURL: URL?
    @Published private(set) var activeInputSource: String = ""

    private var recorder: AVAudioRecorder?
    private var meterTimer: Timer?
    private var startDate: Date?

    func requestPermissionAndStart(
        format: AudioFormatOption,
        preferBluetooth: Bool = true
    ) async -> Bool {
        let granted = await requestMicrophonePermission()
        permissionDenied = !granted
        guard granted else {
            DiagnosticsLogStore.shared.record(category: "audio", event: "mic_permission_denied")
            return false
        }
        return startRecording(format: format, preferBluetooth: preferBluetooth)
    }

    private func requestMicrophonePermission() async -> Bool {
        await withCheckedContinuation { continuation in
            AVAudioSession.sharedInstance().requestRecordPermission { allowed in
                continuation.resume(returning: allowed)
            }
        }
    }

    private func startRecording(format: AudioFormatOption, preferBluetooth: Bool) -> Bool {
        stopTimers()
        do {
            let session = AVAudioSession.sharedInstance()
            var audioSessionOptions: AVAudioSession.CategoryOptions = [.defaultToSpeaker]
            if preferBluetooth {
                #if compiler(>=6.2)
                audioSessionOptions.insert(.allowBluetoothHFP)
                #else
                audioSessionOptions.insert(.allowBluetooth)
                #endif
            }
            try session.setCategory(
                .playAndRecord,
                mode: .measurement,
                options: audioSessionOptions
            )
            try session.setActive(true)

            let detectedSource = detectActiveInputSource(session: session)
            activeInputSource = detectedSource

            let filename = "malgeul_\(Int(Date().timeIntervalSince1970))_\(UUID().uuidString.prefix(8)).\(format.fileExtension)"
            let url = FileManager.default.temporaryDirectory.appendingPathComponent(filename)

            let rec = try AVAudioRecorder(url: url, settings: format.recorderSettings)
            rec.isMeteringEnabled = true
            rec.prepareToRecord()
            guard rec.record() else {
                DiagnosticsLogStore.shared.record(category: "audio", event: "record_start_returned_false")
                return false
            }

            recorder = rec
            currentFileURL = url
            startDate = Date()
            elapsedSeconds = 0
            waveformSamples = Array(repeating: 0.08, count: 28)
            isRecording = true
            DiagnosticsLogStore.shared.record(
                category: "audio",
                event: "record_started format=\(format.rawValue) source=\(detectedSource) bt_pref=\(preferBluetooth)"
            )
            return scheduleMeterTimer()
        } catch {
            isRecording = false
            currentFileURL = nil
            DiagnosticsLogStore.shared.record(category: "audio", event: "record_start_error \(error.localizedDescription)")
            return false
        }
    }

    private func scheduleMeterTimer() -> Bool {
        meterTimer = Timer.scheduledTimer(withTimeInterval: 0.06, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.sampleMeter()
            }
        }
        return true
    }

    private func detectActiveInputSource(session: AVAudioSession) -> String {
        let inputs = session.currentRoute.inputs
        for input in inputs {
            let port = input.portType
            if port == .bluetoothHFP || port == .bluetoothA2DP || port == .bluetoothLE {
                return AppSettings.sourceBluetooth
            }
        }
        return AppSettings.sourcePhone
    }

    private func sampleMeter() {
        guard let recorder, isRecording else { return }
        recorder.updateMeters()
        let power = recorder.averagePower(forChannel: 0)
        // Normalize -55 dB ... 0 dB into 0.08 ... 1.0
        let normalized = max(0.08, min(1.0, CGFloat((power + 55.0) / 55.0)))
        waveformSamples.removeFirst()
        waveformSamples.append(normalized)
        if let startDate {
            elapsedSeconds = Date().timeIntervalSince(startDate)
        }
    }

    /// Stops recording and returns the recorded URL + duration + detected mic source.
    func stopRecording() -> (url: URL, duration: TimeInterval, source: String)? {
        guard isRecording, let url = currentFileURL else { return nil }
        let duration = elapsedSeconds
        let source = activeInputSource
        recorder?.stop()
        recorder = nil
        stopTimers()
        isRecording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        DiagnosticsLogStore.shared.record(
            category: "audio",
            event: "record_stopped duration_s=\(Int(duration.rounded())) source=\(source)"
        )
        return (url, duration, source)
    }

    /// Cancels recording and deletes the temporary audio file.
    func cancelRecording() {
        let tempURL = currentFileURL
        recorder?.stop()
        recorder = nil
        stopTimers()
        isRecording = false
        elapsedSeconds = 0
        waveformSamples = Array(repeating: 0.08, count: 28)
        currentFileURL = nil
        if let tempURL {
            try? FileManager.default.removeItem(at: tempURL)
        }
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        DiagnosticsLogStore.shared.record(category: "audio", event: "record_cancelled")
    }

    private func stopTimers() {
        meterTimer?.invalidate()
        meterTimer = nil
    }
}
