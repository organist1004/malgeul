package com.jaewon.malgeul

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 16kHz / 16bit / Mono PCM을 녹음해 표준 WAV 파일로 완성하는 레코더.
 *
 * 방식: 녹음 시작 시 파일 맨 앞에 44바이트 헤더 자리를 비워 두고(0으로 채움)
 * 별도 스레드가 PCM을 이어 쓴다. 정지 시 기록 스레드를 join한 뒤
 * RandomAccessFile로 실제 데이터 크기에 맞는 WAV 헤더를 덮어써 완성한다.
 *
 * 주: [startRecording]의 런타임 권한(RECORD_AUDIO) 요청은 MainActivity가 담당한다.
 * 권한이 없거나 기기가 마이크를 막으면 AudioRecord 초기화가 실패하고 false를 돌려준다
 * (조용히 실패하지 않고 호출자가 토스트로 알릴 수 있게 한다).
 */
class AudioRecorder {

    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val channelCount = 1
    private val bitsPerSample = 16

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null

    // 메인 스레드와 기록 스레드가 함께 읽고 쓰므로 가시성 보장을 위해 @Volatile (설화씨 검증 지적, 2026-11-11)
    @Volatile
    private var isRecording = false

    private var outputFile: File? = null
    private var totalPcmBytes: Long = 0

    val recording: Boolean
        get() = isRecording

    /**
     * 녹음을 시작한다. 성공하면 true.
     * 이미 녹음 중이거나 AudioRecord를 만들 수 없으면 false.
     */
    @SuppressLint("MissingPermission")
    fun startRecording(context: Context, useVoiceCommunication: Boolean = false): Boolean {
        if (isRecording) return false

        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        // getMinBufferSize는 실패 시 ERROR(-1)/ERROR_BAD_VALUE(-2)를 돌려준다.
        val bufferSize = if (minBuffer > 0) minBuffer * 2 else FALLBACK_BUFFER_SIZE

        // v0.2.19: 블루투스 통신 장치로 라우팅된 녹음은 VOICE_COMMUNICATION
        // 소스를 쓴다 (설화씨 리서치 채택). SCO/HFP 경로는 이 소스가 정석이고,
        // MIC 소스는 통신 장치가 지정돼 있어도 기기 따라 내장 마이크로 새는
        // 사례가 보고돼 왔다. 폰 마이크 녹음은 종전 MIC 그대로.
        val audioSource = if (useVoiceCommunication) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.MIC
        }
        val record = try {
            AudioRecord(
                audioSource,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord 생성 실패", e)
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord 초기화 실패 (state=${record.state})")
            record.release()
            return false
        }

        // 녹음마다 고유한 파일명을 쓴다 (v0.8). 종전에는 고정 이름
        // (record_temp.wav)이라, 앞 녹음의 전사가 끝나기 전에 새 녹음을
        // 시작하면 새 녹음이 앞 파일을 덮어써 앞 전사가 유실됐다
        // (2026-12-11 재원씨 지적 — 전사 큐 도입과 한 세트).
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US)
            .format(java.util.Date())
        val file = File(context.cacheDir, "recording_$stamp.wav")
        audioRecord = record
        outputFile = file
        totalPcmBytes = 0
        isRecording = true

        try {
            record.startRecording()
        } catch (e: Exception) {
            // 안드로이드 11+ 백그라운드 마이크 제한 등에 걸리면 여기서 예외가 날 수 있다.
            Log.e(TAG, "녹음 시작 실패", e)
            isRecording = false
            audioRecord = null
            outputFile = null
            record.release()
            return false
        }

        recordingThread = Thread { writePcmLoop(file, record, bufferSize) }.apply {
            name = "dictation-recorder"
            start()
        }
        return true
    }

    /** 기록 스레드 본체: 헤더 자리를 먼저 쓰고, 그 뒤에 PCM을 계속 append한다. */
    private fun writePcmLoop(file: File, record: AudioRecord, bufferSize: Int) {
        val buffer = ByteArray(bufferSize)
        try {
            FileOutputStream(file).use { out ->
                out.write(ByteArray(WAV_HEADER_SIZE)) // 헤더 자리 (정지 시 패치)
                while (isRecording) {
                    val read = try {
                        record.read(buffer, 0, buffer.size)
                    } catch (e: Exception) {
                        Log.w(TAG, "AudioRecord.read 예외 — 기록 종료", e)
                        break
                    }
                    when {
                        read > 0 -> {
                            out.write(buffer, 0, read)
                            totalPcmBytes += read
                        }
                        read == AudioRecord.ERROR_INVALID_OPERATION ||
                            read == AudioRecord.ERROR_DEAD_OBJECT -> {
                            Log.w(TAG, "AudioRecord.read 오류($read) — 기록 종료")
                            break
                        }
                        // read == 0 또는 ERROR(-1): 다음 루프에서 다시 시도
                    }
                }
                out.flush()
            }
        } catch (e: IOException) {
            Log.e(TAG, "녹음 파일 기록 실패", e)
        }
    }

    /**
     * 녹음을 멈추고 WAV 헤더까지 완성된 파일을 돌려준다.
     * 녹음된 PCM이 없으면 파일을 지우고 null을 돌려준다.
     */
    fun stopRecording(): File? {
        if (!isRecording && audioRecord == null) return null
        isRecording = false

        val record = audioRecord
        audioRecord = null
        try {
            record?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord.stop 예외", e)
        }
        // 기록 스레드가 파일을 닫을 때까지 기다린 뒤에 헤더를 패치한다.
        try {
            recordingThread?.join(JOIN_TIMEOUT_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        recordingThread = null
        record?.release()

        val file = outputFile
        outputFile = null
        if (file == null) return null
        if (totalPcmBytes <= 0L) {
            file.delete()
            return null
        }
        patchWavHeader(file, totalPcmBytes)
        return file
    }

    /** 녹음을 취소하고 임시 파일까지 지운다 (서비스 종료 시 사용). */
    fun cancelRecording() {
        val file = stopRecording()
        file?.delete()
    }

    private fun patchWavHeader(file: File, pcmBytes: Long) {
        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(buildWavHeader(pcmBytes))
            }
        } catch (e: IOException) {
            Log.e(TAG, "WAV 헤더 패치 실패", e)
        }
    }

    /** 표준 44바이트 PCM WAV 헤더를 만든다. 모든 정수 필드는 little-endian. */
    private fun buildWavHeader(pcmBytes: Long): ByteArray {
        val byteRate = sampleRate * channelCount * bitsPerSample / 8
        val blockAlign = channelCount * bitsPerSample / 8
        val header = ByteArray(WAV_HEADER_SIZE)

        writeAscii(header, 0, "RIFF")
        writeIntLE(header, 4, (36 + pcmBytes).toInt()) // ChunkSize
        writeAscii(header, 8, "WAVE")
        writeAscii(header, 12, "fmt ")
        writeIntLE(header, 16, 16) // Subchunk1Size (PCM)
        writeShortLE(header, 20, 1) // AudioFormat = PCM
        writeShortLE(header, 22, channelCount)
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate)
        writeShortLE(header, 32, blockAlign)
        writeShortLE(header, 34, bitsPerSample)
        writeAscii(header, 36, "data")
        writeIntLE(header, 40, pcmBytes.toInt()) // Subchunk2Size
        return header
    }

    private fun writeAscii(target: ByteArray, offset: Int, text: String) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, target, offset, bytes.size)
    }

    private fun writeIntLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
        target[offset + 2] = ((value shr 16) and 0xFF).toByte()
        target[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    companion object {
        private const val TAG = "AudioRecorder"
        // (v0.8에서 녹음별 고유 파일명으로 교체 — 고정 이름 상수는 제거)
        private const val WAV_HEADER_SIZE = 44
        private const val FALLBACK_BUFFER_SIZE = 4096
        private const val JOIN_TIMEOUT_MS = 1500L
    }
}
