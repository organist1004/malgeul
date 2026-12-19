package com.jaewon.malgeul

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.FileInputStream

/**
 * 녹음된 WAV(16kHz/16bit/Mono PCM)를 AAC-LC in M4A로 압축한다 (v0.2.0).
 *
 * 목적은 실외(셀룰러) 업로드 지연 개선이다. WAV는 초당 32KB라 30초
 * 받아쓰기가 약 1MB지만, AAC 48kbps면 약 180KB로 줄어든다. 녹음
 * 경로(AudioRecord + 블루투스 라우팅)는 실기기에서 검증된 그대로 두고,
 * 업로드 직전에만 변환한다. 서버 래퍼가 .m4a를 받아 afconvert로
 * 16kHz WAV로 되돌려 whisper-server에 넘긴다.
 *
 * 변환이 실패하거나 결과가 원본보다 크면 호출자가 WAV로 폴백하므로,
 * 이 함수는 성공 시에만 true를 돌려주고 실패 시 출력 파일을 지운다.
 */
object AudioCompressor {

    private const val TAG = "AudioCompressor"
    private const val AAC_BIT_RATE = 48_000
    private const val CODEC_TIMEOUT_US = 10_000L

    fun compressWavToM4a(wavFile: File, outFile: File): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val parsed = readWavPcm(wavFile) ?: return false
            val (pcm, sampleRate, channels) = parsed

            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, AAC_BIT_RATE)
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC
                )
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var trackIndex = -1
            var muxerStarted = false
            var inputOffset = 0
            var samplesFed = 0L
            val bytesPerFrame = 2 * channels // 16bit PCM
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer == null) {
                            inputDone = true
                        } else {
                            inBuffer.clear()
                            val remaining = pcm.size - inputOffset
                            if (remaining <= 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0,
                                    presentationTimeUs(samplesFed, sampleRate),
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val chunk = minOf(remaining, inBuffer.remaining())
                                inBuffer.put(pcm, inputOffset, chunk)
                                codec.queueInputBuffer(
                                    inIndex, 0, chunk,
                                    presentationTimeUs(samplesFed, sampleRate),
                                    0
                                )
                                inputOffset += chunk
                                samplesFed += chunk / bytesPerFrame
                            }
                        }
                    }
                }

                when (val outIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit // 다음 루프에서 재시도
                    else -> {
                        if (outIndex >= 0) {
                            val outBuffer = codec.getOutputBuffer(outIndex)
                            if (outBuffer != null && bufferInfo.size > 0 && muxerStarted) {
                                outBuffer.position(bufferInfo.offset)
                                outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuffer, bufferInfo)
                            }
                            val eos = bufferInfo.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(outIndex, false)
                            if (eos) outputDone = true
                        }
                    }
                }
            }

            if (!muxerStarted || outFile.length() <= 0L) {
                Log.w(TAG, "AAC 인코딩 산출물이 없음 (muxerStarted=$muxerStarted)")
                outFile.delete()
                return false
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "WAV→M4A 압축 실패 — WAV로 폴백", e)
            try {
                outFile.delete()
            } catch (_: Exception) {
            }
            return false
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun presentationTimeUs(samples: Long, sampleRate: Int): Long =
        samples * 1_000_000L / sampleRate

    /**
     * AudioRecorder가 만든 표준 44바이트 헤더 WAV에서 PCM 본문을 읽는다.
     * 형식이 다르면(헤더 변형 등) null — 호출자가 WAV 업로드로 폴백한다.
     * 반환: (PCM 바이트, 샘플레이트, 채널 수)
     */
    private fun readWavPcm(wavFile: File): Triple<ByteArray, Int, Int>? {
        val bytes = try {
            FileInputStream(wavFile).use { it.readBytes() }
        } catch (e: Exception) {
            Log.e(TAG, "WAV 읽기 실패", e)
            return null
        }
        if (bytes.size <= 44) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE" ||
            String(bytes, 36, 4, Charsets.US_ASCII) != "data"
        ) {
            Log.w(TAG, "표준 WAV 헤더가 아님 — 압축 건너뜀")
            return null
        }
        val channels = readShortLE(bytes, 22)
        val sampleRate = readIntLE(bytes, 24)
        val bitsPerSample = readShortLE(bytes, 34)
        val dataSize = readIntLE(bytes, 40)
        if (bitsPerSample != 16 || channels < 1 || sampleRate < 8_000 ||
            dataSize <= 0 || 44 + dataSize > bytes.size
        ) {
            Log.w(TAG, "WAV 제원이 예상과 다름 (ch=$channels rate=$sampleRate bits=$bitsPerSample data=$dataSize)")
            return null
        }
        return Triple(bytes.copyOfRange(44, 44 + dataSize), sampleRate, channels)
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readShortLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
