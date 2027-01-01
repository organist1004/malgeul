import Foundation
import AVFoundation
import CoreAudio
import CoreGraphics

struct AudioInputDevice: Identifiable, Equatable {
    let id: AudioDeviceID
    let uid: String
    let name: String
}

/// macOS microphone capture using `AVAudioRecorder` with CoreAudio input device selection.
/// Records clean 16kHz mono audio (WAV PCM or M4A AAC) matching the server API contract.
final class AudioRecorderService: NSObject, AVAudioRecorderDelegate {
    private var recorder: AVAudioRecorder?
    private var currentURL: URL?
    private var startTime: Date?
    private var previousDefaultInputID: AudioDeviceID?
    private(set) var isRecording = false

    static func listInputDevices() -> [AudioInputDevice] {
        var propertyAddress = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDevices,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var dataSize: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(AudioObjectID(kAudioObjectSystemObject), &propertyAddress, 0, nil, &dataSize) == noErr,
              dataSize > 0 else {
            return []
        }
        let count = Int(dataSize) / MemoryLayout<AudioDeviceID>.size
        var deviceIDs = [AudioDeviceID](repeating: 0, count: count)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &propertyAddress, 0, nil, &dataSize, &deviceIDs) == noErr else {
            return []
        }

        var results: [AudioInputDevice] = []
        for id in deviceIDs {
            guard hasInputChannels(deviceID: id),
                  let uid = stringProperty(deviceID: id, selector: kAudioDevicePropertyDeviceUID),
                  let name = stringProperty(deviceID: id, selector: kAudioObjectPropertyName) else {
                continue
            }
            results.append(AudioInputDevice(id: id, uid: uid, name: name))
        }
        return results
    }

    static func currentAuthorizationStatus() -> AVAuthorizationStatus {
        AVCaptureDevice.authorizationStatus(for: .audio)
    }

    static func requestPermission(completion: @escaping (Bool) -> Void) {
        let status = AVCaptureDevice.authorizationStatus(for: .audio)
        switch status {
        case .authorized:
            DiagnosticsLogStore.shared.record(category: "mic", event: "permission_status=authorized")
            completion(true)
        case .notDetermined:
            DiagnosticsLogStore.shared.record(category: "mic", event: "permission_request")
            AVCaptureDevice.requestAccess(for: .audio) { granted in
                DiagnosticsLogStore.shared.record(category: "mic", event: "permission_result granted=\(granted)")
                DispatchQueue.main.async { completion(granted) }
            }
        case .denied, .restricted:
            DiagnosticsLogStore.shared.record(category: "mic", event: "permission_denied status=\(status.rawValue)")
            completion(false)
        @unknown default:
            DiagnosticsLogStore.shared.record(category: "mic", event: "permission_denied status=unknown")
            completion(false)
        }
    }

    func startRecording(format: AudioFormatOption, outputURL: URL, preferredMicUID: String) throws {
        stopIfNeeded()

        if !preferredMicUID.isEmpty,
           let target = Self.listInputDevices().first(where: { $0.uid == preferredMicUID }),
           let currentDefault = Self.currentDefaultInputDeviceID(),
           currentDefault != target.id {
            previousDefaultInputID = currentDefault
            Self.setDefaultInputDeviceID(target.id)
        } else {
            previousDefaultInputID = nil
        }

        let rec = try AVAudioRecorder(url: outputURL, settings: format.recorderSettings)
        rec.delegate = self
        rec.isMeteringEnabled = true
        guard rec.prepareToRecord(), rec.record() else {
            restoreDefaultInputIfNeeded()
            throw NSError(domain: "MalgeulAudio", code: -1, userInfo: [NSLocalizedDescriptionKey: "Failed to start audio recorder"])
        }
        self.recorder = rec
        self.currentURL = outputURL
        self.startTime = Date()
        self.isRecording = true
        DiagnosticsLogStore.shared.record(category: "audio", event: "record_start fmt=\(format.rawValue)")
    }

    func stopRecording() -> (url: URL, duration: TimeInterval)? {
        guard let rec = recorder, let url = currentURL else {
            restoreDefaultInputIfNeeded()
            return nil
        }
        let duration = max(0, Date().timeIntervalSince(startTime ?? Date()))
        rec.stop()
        recorder = nil
        currentURL = nil
        startTime = nil
        isRecording = false
        restoreDefaultInputIfNeeded()
        DiagnosticsLogStore.shared.record(category: "audio", event: String(format: "record_stop dur=%.2f", duration))
        return (url, duration)
    }


    func currentNormalizedLevel() -> CGFloat {
        guard let rec = recorder, isRecording else { return 0 }
        rec.updateMeters()
        let power = rec.averagePower(forChannel: 0) // -160 dB ... 0 dB
        let clamped = max(-55.0, min(0.0, Double(power)))
        let normalized = (clamped + 55.0) / 55.0
        return CGFloat(pow(normalized, 1.4))
    }

    func cancelRecording() {
        if let rec = recorder {
            rec.stop()
        }
        if let url = currentURL {
            try? FileManager.default.removeItem(at: url)
        }
        recorder = nil
        currentURL = nil
        startTime = nil
        isRecording = false
        restoreDefaultInputIfNeeded()
    }

    private func stopIfNeeded() {
        if recorder != nil {
            cancelRecording()
        }
    }

    private func restoreDefaultInputIfNeeded() {
        if let prev = previousDefaultInputID {
            Self.setDefaultInputDeviceID(prev)
            previousDefaultInputID = nil
        }
    }

    private static func currentDefaultInputDeviceID() -> AudioDeviceID? {
        var deviceID = AudioDeviceID(0)
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultInputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, &size, &deviceID)
        return status == noErr ? deviceID : nil
    }

    private static func setDefaultInputDeviceID(_ deviceID: AudioDeviceID) {
        var id = deviceID
        let size = UInt32(MemoryLayout<AudioDeviceID>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultInputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        _ = AudioObjectSetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, size, &id)
    }

    private static func hasInputChannels(deviceID: AudioDeviceID) -> Bool {
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyStreamConfiguration,
            mScope: kAudioDevicePropertyScopeInput,
            mElement: kAudioObjectPropertyElementMain
        )
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(deviceID, &address, 0, nil, &size) == noErr, size > 0 else {
            return false
        }
        let rawPtr = UnsafeMutableRawPointer.allocate(byteCount: Int(size), alignment: MemoryLayout<AudioBufferList>.alignment)
        defer { rawPtr.deallocate() }
        guard AudioObjectGetPropertyData(deviceID, &address, 0, nil, &size, rawPtr) == noErr else {
            return false
        }
        let listPtr = rawPtr.assumingMemoryBound(to: AudioBufferList.self)
        let buffers = UnsafeMutableAudioBufferListPointer(listPtr)
        return buffers.contains(where: { $0.mNumberChannels > 0 })
    }

    private static func stringProperty(deviceID: AudioDeviceID, selector: AudioObjectPropertySelector) -> String? {
        var address = AudioObjectPropertyAddress(
            mSelector: selector,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var value: CFString = "" as CFString
        var size = UInt32(MemoryLayout<CFString>.size)
        let status = withUnsafeMutablePointer(to: &value) { ptr in
            AudioObjectGetPropertyData(deviceID, &address, 0, nil, &size, ptr)
        }
        return status == noErr ? (value as String) : nil
    }
}
