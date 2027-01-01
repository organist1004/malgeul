import Foundation
import AVFoundation

struct AudioSilenceAnalysis: Equatable {
    let durationSeconds: TimeInterval
    let rmsDBFS: Double
    let peakAmplitude: Double
    let activeFrameCount: Int
    let totalFrameCount: Int
    let activeFrameRatio: Double
    let isSilent: Bool
    let reason: String
}

/// Client-side pre-upload silence and energy gate (Row 151).
/// Prevents Whisper hallucinations on silent or accidental-tap recordings
/// without clipping quiet speech.
enum AudioSilenceDetector {
    static let minDurationSeconds: TimeInterval = 0.4
    static let minPeakAmplitude: Double = 0.015       // ~ -36.5 dBFS peak
    static let minRMSDBFS: Double = -52.0             // overall RMS floor
    static let frameActiveDBFS: Double = -45.0        // 20ms frame speech activity threshold
    static let minActiveFrameCount: Int = 4           // >= 80ms total active frames
    static let minActiveFrameRatio: Double = 0.03     // or >= 3% active frames
    static let frameDurationSeconds: Double = 0.02    // 20ms frames

    static func analyze(url: URL, fallbackDuration: TimeInterval = 0) -> AudioSilenceAnalysis {
        if let decoded = loadMonoSamples(url: url), !decoded.samples.isEmpty, decoded.sampleRate > 0 {
            return evaluate(samples: decoded.samples, sampleRate: decoded.sampleRate)
        }
        // Fail open when file cannot be decoded locally, except for obviously short taps.
        let dur = max(0, fallbackDuration)
        let tooShort = dur < minDurationSeconds
        return AudioSilenceAnalysis(
            durationSeconds: dur,
            rmsDBFS: tooShort ? -100.0 : 0.0,
            peakAmplitude: tooShort ? 0.0 : 1.0,
            activeFrameCount: 0,
            totalFrameCount: 0,
            activeFrameRatio: 0.0,
            isSilent: tooShort,
            reason: tooShort ? "too_short" : "decode_bypass"
        )
    }

    static func evaluate(samples: [Float], sampleRate: Double) -> AudioSilenceAnalysis {
        let count = samples.count
        let duration = sampleRate > 0 ? Double(count) / sampleRate : 0
        guard count > 0, sampleRate > 0 else {
            return AudioSilenceAnalysis(
                durationSeconds: 0,
                rmsDBFS: -100.0,
                peakAmplitude: 0.0,
                activeFrameCount: 0,
                totalFrameCount: 0,
                activeFrameRatio: 0.0,
                isSilent: true,
                reason: "empty"
            )
        }

        var sumSq: Double = 0
        var peak: Double = 0
        for s in samples {
            let v = Double(s)
            sumSq += v * v
            let a = abs(v)
            if a > peak { peak = a }
        }
        let rms = sqrt(sumSq / Double(count))
        let rmsDBFS = rms > 1e-10 ? max(-100.0, 20.0 * log10(rms)) : -100.0

        let frameSize = max(1, Int((sampleRate * frameDurationSeconds).rounded()))
        let activeLinearThreshold = pow(10.0, frameActiveDBFS / 20.0)
        var activeFrames = 0
        var totalFrames = 0
        var idx = 0
        while idx < count {
            let end = min(count, idx + frameSize)
            var frameSumSq: Double = 0
            for j in idx..<end {
                let v = Double(samples[j])
                frameSumSq += v * v
            }
            let frameRMS = sqrt(frameSumSq / Double(end - idx))
            if frameRMS >= activeLinearThreshold {
                activeFrames += 1
            }
            totalFrames += 1
            idx = end
        }
        let activeRatio = totalFrames > 0 ? Double(activeFrames) / Double(totalFrames) : 0.0

        let reason: String
        let isSilent: Bool
        if duration < minDurationSeconds {
            isSilent = true
            reason = "too_short"
        } else if peak < minPeakAmplitude {
            isSilent = true
            reason = "low_peak"
        } else if rmsDBFS < minRMSDBFS {
            isSilent = true
            reason = "low_rms"
        } else if activeFrames < minActiveFrameCount && activeRatio < minActiveFrameRatio {
            isSilent = true
            reason = "low_active_frames"
        } else {
            isSilent = false
            reason = "ok"
        }

        return AudioSilenceAnalysis(
            durationSeconds: duration,
            rmsDBFS: rmsDBFS,
            peakAmplitude: peak,
            activeFrameCount: activeFrames,
            totalFrameCount: totalFrames,
            activeFrameRatio: activeRatio,
            isSilent: isSilent,
            reason: reason
        )
    }

    private static func loadMonoSamples(url: URL) -> (samples: [Float], sampleRate: Double)? {
        guard let file = try? AVAudioFile(forReading: url) else {
            return nil
        }
        let format = file.processingFormat
        let frameCount = AVAudioFrameCount(file.length)
        guard frameCount > 0,
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frameCount) else {
            return nil
        }
        do {
            try file.read(into: buffer)
        } catch {
            return nil
        }
        let channels = Int(format.channelCount)
        let n = Int(buffer.frameLength)
        guard channels > 0, n > 0, let channelData = buffer.floatChannelData else {
            return nil
        }
        if channels == 1 {
            let ptr = channelData[0]
            return (Array(UnsafeBufferPointer(start: ptr, count: n)), format.sampleRate)
        }
        var mono = [Float](repeating: 0, count: n)
        for ch in 0..<channels {
            let ptr = channelData[ch]
            for i in 0..<n {
                mono[i] += ptr[i]
            }
        }
        let inv = 1.0 / Float(channels)
        for i in 0..<n {
            mono[i] *= inv
        }
        return (mono, format.sampleRate)
    }
}
