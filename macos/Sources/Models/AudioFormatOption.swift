import Foundation
import AVFoundation

enum AudioFormatOption: String, CaseIterable, Identifiable, Codable {
    case wav16k = "wav16k"
    case m4a16k = "m4a16k"

    var id: String { rawValue }

    var localizationKey: String {
        switch self {
        case .wav16k: return "audio_wav_16k"
        case .m4a16k: return "audio_m4a_16k"
        }
    }

    var fileExtension: String {
        switch self {
        case .wav16k: return "wav"
        case .m4a16k: return "m4a"
        }
    }

    var mimeType: String {
        switch self {
        case .wav16k: return "audio/wav"
        case .m4a16k: return "audio/mp4"
        }
    }

    var recorderSettings: [String: Any] {
        switch self {
        case .wav16k:
            return [
                AVFormatIDKey: Int(kAudioFormatLinearPCM),
                AVSampleRateKey: 16000.0,
                AVNumberOfChannelsKey: 1,
                AVLinearPCMBitDepthKey: 16,
                AVLinearPCMIsBigEndianKey: false,
                AVLinearPCMIsFloatKey: false
            ]
        case .m4a16k:
            return [
                AVFormatIDKey: Int(kAudioFormatMPEG4AAC),
                AVSampleRateKey: 16000.0,
                AVNumberOfChannelsKey: 1,
                AVEncoderAudioQualityKey: AVAudioQuality.high.rawValue,
                AVEncoderBitRateKey: 48000
            ]
        }
    }
}
