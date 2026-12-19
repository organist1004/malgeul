package com.jaewon.malgeul

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 전사 큐 + 히스토리 보존 저장소 (v0.8, 0.8 공개 베타 필수 항목).
 *
 * 도입 배경 (2026-12-11 재원씨 지적): 종전에는 녹음 파일명이 고정이라
 * 앞 전사가 끝나기 전에 새 녹음을 시작하면 앞 녹음이 덮어써 유실됐고,
 * 전사 결과도 삽입이 끝나면 어디에도 남지 않았다. 이제 녹음마다 한
 * 건의 기록을 만들어 파일(filesDir/transcription_history.json)에
 * 보관한다.
 *
 * - 상태: QUEUED(대기) → PROCESSING(전사 중) → DONE(완료) / FAILED(실패).
 * - 실패한 건은 오디오 파일을 지우지 않고 [Entry.audioPath]에 남겨,
 *   기록 탭에서 다시 전사할 수 있게 한다 (히스토리 보존).
 * - 완료한 건은 오디오를 지우고 텍스트만 남긴다.
 * - 앱·서비스가 죽었다 살아나면 PROCESSING으로 남은 건은 오디오가
 *   남아 있는 한 QUEUED로 되돌려 다시 처리한다 ([recoverOnStartup]).
 *
 * 접근성 서비스와 설정 화면(MainActivity)이 같은 파일을 보므로, 모든
 * 연산은 정적 잠금 아래서 "읽기 → 수정 → 쓰기"를 한 번에 수행한다.
 */
class TranscriptionStore(context: Context) {

    /** 복구 오류 문구처럼 저장 시점에 문자열로 굳는 UI 문구 해석용 (v0.8.7). */
    private val appContext: Context = context.applicationContext

    enum class Status { QUEUED, PROCESSING, DONE, FAILED }

    data class Entry(
        val id: Long,
        val createdAtMs: Long,
        val durationSec: Int,
        val model: String,
        val status: Status,
        val text: String?,
        val error: String?,
        val audioPath: String?,
        /** 게이트 2차에서 환각 의심으로 삽입하지 않고 버린 완료 건. */
        val discarded: Boolean,
    )

    private val storeFile: File =
        File(context.applicationContext.filesDir, STORE_FILE_NAME)

    /** 새 전사 건을 QUEUED로 등록한다. [audioPath]는 보존할 녹음 파일 경로. */
    fun addQueued(durationSec: Int, model: String, audioPath: String): Entry {
        synchronized(LOCK) {
            val entries = loadLocked()
            val entry = Entry(
                id = System.currentTimeMillis(),
                createdAtMs = System.currentTimeMillis(),
                durationSec = durationSec,
                model = model,
                status = Status.QUEUED,
                text = null,
                error = null,
                audioPath = audioPath,
                discarded = false,
            )
            entries.add(entry)
            trimLocked(entries)
            saveLocked(entries)
            return entry
        }
    }

    fun update(
        id: Long,
        status: Status,
        text: String? = null,
        error: String? = null,
        audioPath: String? = KEEP_AUDIO,
        discarded: Boolean = false,
    ) {
        synchronized(LOCK) {
            val entries = loadLocked()
            val idx = entries.indexOfFirst { it.id == id }
            if (idx < 0) return
            val old = entries[idx]
            entries[idx] = old.copy(
                status = status,
                text = text ?: old.text,
                error = error,
                audioPath = if (audioPath === KEEP_AUDIO) old.audioPath else audioPath,
                discarded = discarded || old.discarded,
            )
            saveLocked(entries)
        }
    }

    /** 최신순 전체 기록. */
    fun entries(): List<Entry> = synchronized(LOCK) { loadLocked().reversed() }

    fun entry(id: Long): Entry? = synchronized(LOCK) {
        loadLocked().firstOrNull { it.id == id }
    }

    /** 대기 + 전사 중 건수 (기록 탭의 큐 표시와 파형 표시 판단에 쓴다). */
    fun pendingCount(): Int = synchronized(LOCK) {
        loadLocked().count { it.status == Status.QUEUED || it.status == Status.PROCESSING }
    }

    /**
     * 서비스 시작 시 복구: PROCESSING으로 남은 건은 중단된 것이므로
     * 오디오가 남아 있으면 QUEUED로 되돌리고, 오디오가 없으면 FAILED로
     * 마감한다. 되돌린 건 목록을 돌려주니 서비스가 큐에 다시 넣는다.
     */
    fun recoverOnStartup(): List<Entry> {
        synchronized(LOCK) {
            val entries = loadLocked()
            val recovered = mutableListOf<Entry>()
            var changed = false
            for (i in entries.indices) {
                val e = entries[i]
                if (e.status == Status.PROCESSING || e.status == Status.QUEUED) {
                    val audio = e.audioPath?.let { File(it) }
                    if (audio != null && audio.exists()) {
                        if (e.status != Status.QUEUED) {
                            entries[i] = e.copy(status = Status.QUEUED, error = null)
                            changed = true
                        }
                        recovered.add(entries[i])
                    } else if (e.status == Status.PROCESSING) {
                        entries[i] = e.copy(
                            status = Status.FAILED,
                            error = AppLocale.wrap(appContext)
                                .getString(R.string.error_store_interrupted),
                            audioPath = null,
                        )
                        changed = true
                    }
                }
            }
            if (changed) saveLocked(entries)
            return recovered
        }
    }

    // ---- 내부: 잠금 보유 전제의 파일 입출력 ----

    private fun loadLocked(): MutableList<Entry> {
        if (!storeFile.exists()) return mutableListOf()
        val raw = try {
            storeFile.readText()
        } catch (e: Exception) {
            return mutableListOf()
        }
        if (raw.isBlank()) return mutableListOf()
        val result = mutableListOf<Entry>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(
                    Entry(
                        id = obj.getLong("id"),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        durationSec = obj.optInt("durationSec", 0),
                        model = obj.optString("model", ""),
                        status = try {
                            Status.valueOf(obj.getString("status"))
                        } catch (e: Exception) {
                            Status.FAILED
                        },
                        text = obj.optString("text", "").ifEmpty { null },
                        error = obj.optString("error", "").ifEmpty { null },
                        audioPath = obj.optString("audioPath", "").ifEmpty { null },
                        discarded = obj.optBoolean("discarded", false),
                    )
                )
            }
        } catch (e: Exception) {
            // 파일이 깨졌으면 기록을 잃지 않으려 백업으로 남기고 빈 목록으로 시작한다.
            try {
                storeFile.copyTo(
                    File(storeFile.parentFile, "$STORE_FILE_NAME.broken"),
                    overwrite = true
                )
            } catch (_: Exception) {
            }
            return mutableListOf()
        }
        return result
    }

    private fun saveLocked(entries: List<Entry>) {
        val array = JSONArray()
        for (e in entries) {
            val obj = JSONObject()
            obj.put("id", e.id)
            obj.put("createdAtMs", e.createdAtMs)
            obj.put("durationSec", e.durationSec)
            obj.put("model", e.model)
            obj.put("status", e.status.name)
            obj.put("text", e.text ?: "")
            obj.put("error", e.error ?: "")
            obj.put("audioPath", e.audioPath ?: "")
            obj.put("discarded", e.discarded)
            array.put(obj)
        }
        try {
            storeFile.writeText(array.toString())
        } catch (e: Exception) {
            // 저장 실패는 전사 자체를 막지 않는다 — 호출부가 로그로 남긴다.
        }
    }

    /** 상한을 넘으면 완료 건부터 오래된 순으로 버린다 (실패 건의 오디오는 보존 우선). */
    private fun trimLocked(entries: MutableList<Entry>) {
        while (entries.size > MAX_ENTRIES) {
            val doneIdx = entries.indexOfFirst { it.status == Status.DONE }
            if (doneIdx >= 0) {
                entries.removeAt(doneIdx)
            } else {
                entries.removeAt(0)
            }
        }
    }

    companion object {
        private const val STORE_FILE_NAME = "transcription_history.json"
        private const val MAX_ENTRIES = 200

        /** update()에서 "오디오 경로는 그대로 둔다"는 뜻의 표식 (실제 경로와 겹치지 않는 값). */
        const val KEEP_AUDIO: String = "\u0000KEEP_AUDIO_PATH\u0000"

        private val LOCK = Any()
    }
}
