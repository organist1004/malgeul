package com.jaewon.malgeul

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** 전사 요청 결과. 토스트 문구를 나누기 위해 실패 원인을 구분한다. */
sealed class TranscribeResult {
    data class Success(val text: String) : TranscribeResult()

    /** 서버는 응답했지만 인식된 텍스트가 비어 있음 */
    object EmptyResult : TranscribeResult()

    /** 연결 자체가 안 됨 (네트워크 오류, 타임아웃 포함) */
    object NetworkError : TranscribeResult()

    /** 서버가 오류 코드로 응답했거나 성공 응답 본문을 해석하지 못함 */
    data class ServerError(val code: Int) : TranscribeResult()

    /**
     * 서버 주소 설정 문제로 요청 자체를 보내지 않음 (v0.2.24).
     * 주소 미설정·형식 오류·테일넷 밖 주소가 여기 해당한다. 문구는
     * [problem]을 표시 측에서 UI 언어로 해석해 만든다 (v0.8.7 —
     * AppLocale.problemString). 종전에는 ServerUrlPolicy가 만든 한국어
     * 문구를 그대로 실어 보냈다.
     */
    data class ConfigError(val problem: ServerUrlPolicy.Problem) : TranscribeResult()
}

/** 연결 테스트 결과 (v0.2.24). 실패 사유를 구분해 설정 화면에 표시한다. */
sealed class HealthResult {
    /** health 엔드포인트가 2xx로 응답 — 서버 정상 */
    object Ok : HealthResult()

    /** 서버에는 닿았지만 health 엔드포인트가 없음 (404) — 래퍼 업데이트 필요 */
    object EndpointMissing : HealthResult()

    /** 서버가 오류 코드로 응답 */
    data class ServerError(val code: Int) : HealthResult()

    /** 연결 자체가 안 됨 (Tailscale 꺼짐·주소 오타·서버 꺼짐 등) */
    object NetworkError : HealthResult()

    /** 주소 자체가 검증을 통과하지 못함 — 요청을 보내지 않았다. 문구는 [problem]을 표시 측에서 해석한다 (v0.8.7). */
    data class Invalid(val problem: ServerUrlPolicy.Problem) : HealthResult()
}

/**
 * 전사 서버 클라이언트.
 * - 서버 URL과 모델은 [SettingsStore]에서 읽는다.
 * - 타임아웃은 녹음 길이에 비례: maxOf(5초, 길이 × 1.5).
 * - 네트워크 오류·비정상 응답은 1회까지 재시도한다 (초안 방식 유지).
 */
class WhisperApiClient(private val settings: SettingsStore) {

    suspend fun transcribe(audioFile: File, durationSeconds: Int): TranscribeResult {
        // 주소 검증 게이트 (v0.2.24): 저장된 주소가 테일넷 주소가 아니면
        // 요청 자체를 만들지 않는다. network-security-config가 base
        // 허용이라 플랫폼 차단은 없으므로, 이 게이트가 실제 강제 지점이다.
        // 저장값은 베이스 주소 하나뿐이고 (v0.8.10), 전사 URL은
        // validate()가 정규화한 베이스에서 파생한다 — 연결 테스트의
        // health URL도 같은 베이스에서 파생되므로 두 주소 해석이
        // 어긋날 수 없다. 종전 전체 전사 URL이 저장돼 있어도 validate()가
        // 베이스로 환원해 해석하므로 재입력 없이 그대로 전사된다.
        val validation = ServerUrlPolicy.validate(settings.serverUrl)
        if (validation is ServerUrlPolicy.Validation.Rejected) {
            return TranscribeResult.ConfigError(validation.problem)
        }
        val transcribeUrl =
            ServerUrlPolicy.transcribeUrl(validation as ServerUrlPolicy.Validation.Ok)
        return transcribeValidated(transcribeUrl, audioFile, durationSeconds)
    }

    private suspend fun transcribeValidated(
        transcribeUrl: String,
        audioFile: File,
        durationSeconds: Int
    ): TranscribeResult =
        suspendCancellableCoroutine { continuation ->
            val timeoutSeconds = maxOf(MIN_TIMEOUT_SECONDS, (durationSeconds * 1.5).toLong())

            val client = OkHttpClient.Builder()
                .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build()

            // 업로드 형식: 압축본(.m4a/AAC)이면 audio/mp4, 원본 WAV면 audio/wav.
            // 서버 래퍼가 .m4a를 받아 WAV로 되돌려 전사 서버에 넘긴다 (v0.2.0).
            val mediaType = if (audioFile.name.endsWith(".m4a", ignoreCase = true)) {
                "audio/mp4"
            } else {
                "audio/wav"
            }
            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    audioFile.name,
                    audioFile.asRequestBody(mediaType.toMediaTypeOrNull())
                )

            // 모델 선택 (재원씨 확정 요구사항). 서버 래퍼가 boundary 기준
            // 항목별 파싱으로 이 필드를 읽어 모델 서버를 고른다 (2026-11-15 수정).
            val model = settings.model
            if (model.isNotBlank()) {
                bodyBuilder.addFormDataPart("model", model)
            }

            // 단어 힌트 (v0.2.23): 앱 설정에 등록된 단어가 있으면 prompt
            // 필드로 함께 보낸다. 래퍼는 클라이언트 prompt가 있으면 자기
            // 기본 프롬프트 대신 그것을 그대로 whisper-server의
            // initial_prompt로 전달하므로, SettingsStore.transcribePrompt가
            // 기본 문맥까지 포함한 전체를 조립한다. 단어가 없으면 필드를
            // 보내지 않아 래퍼 기본 프롬프트가 종전대로 주입된다.
            val prompt = settings.transcribePrompt()
            if (prompt != null) {
                bodyBuilder.addFormDataPart("prompt", prompt)
            }

            val request = Request.Builder()
                .url(transcribeUrl)
                .post(bodyBuilder.build())
                .build()

            var attempt = 0
            var currentCall: Call? = null

            // 코루틴이 취소되면 진행 중인 호출도 함께 취소한다.
            continuation.invokeOnCancellation {
                try {
                    currentCall?.cancel()
                } catch (_: Exception) {
                    // 이미 끝난 호출이면 무시
                }
            }

            fun resumeOnce(result: TranscribeResult) {
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            }

            fun executeRequest() {
                val call = client.newCall(request)
                currentCall = call
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isCancelled) return
                        if (attempt < MAX_RETRIES) {
                            attempt++
                            executeRequest()
                        } else {
                            resumeOnce(TranscribeResult.NetworkError)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { resp ->
                            if (continuation.isCancelled) return
                            if (resp.isSuccessful) {
                                val bodyText = try {
                                    resp.body?.string()
                                } catch (e: Exception) {
                                    null
                                }
                                val text = try {
                                    if (bodyText.isNullOrBlank()) {
                                        null
                                    } else {
                                        JSONObject(bodyText).optString("text", "")
                                    }
                                } catch (e: Exception) {
                                    null
                                }
                                when {
                                    text == null -> resumeOnce(TranscribeResult.ServerError(resp.code))
                                    text.isBlank() -> resumeOnce(TranscribeResult.EmptyResult)
                                    else -> resumeOnce(TranscribeResult.Success(text))
                                }
                            } else {
                                if (attempt < MAX_RETRIES) {
                                    attempt++
                                    executeRequest()
                                } else {
                                    resumeOnce(TranscribeResult.ServerError(resp.code))
                                }
                            }
                        }
                    }
                })
            }

            executeRequest()
        }

    /**
     * 연결 테스트 (v0.2.24): 주어진 서버 베이스 주소에서 health URL을
     * 파생해 GET /api/v1/health 를 호출한다 (v0.8.10 — 전사와 같은
     * 정규화 결과에서 파생하므로 테스트가 보는 주소와 전사가 가는
     * 주소가 어긋나지 않는다).
     * 주소가 검증을 통과하지 못하면 요청을 보내지 않고 Invalid로 돌려준다.
     * 타임아웃은 짧게 고정한다 — 살아 있는 서버 확인이 목적이라 긴
     * 대기는 오히려 실패 신호를 늦춘다. 재시도도 하지 않는다.
     */
    suspend fun checkHealth(rawServerUrl: String): HealthResult =
        suspendCancellableCoroutine { continuation ->
            val validation = ServerUrlPolicy.validate(rawServerUrl)
            if (validation is ServerUrlPolicy.Validation.Rejected) {
                continuation.resume(
                    HealthResult.Invalid(validation.problem)
                )
                return@suspendCancellableCoroutine
            }
            val healthUrl =
                ServerUrlPolicy.healthUrl(validation as ServerUrlPolicy.Validation.Ok)

            val client = OkHttpClient.Builder()
                .connectTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder().url(healthUrl).get().build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation {
                try {
                    call.cancel()
                } catch (_: Exception) {
                    // 이미 끝난 호출이면 무시
                }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resume(HealthResult.NetworkError)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        if (!continuation.isActive) return
                        continuation.resume(
                            when {
                                resp.isSuccessful -> HealthResult.Ok
                                resp.code == 404 -> HealthResult.EndpointMissing
                                else -> HealthResult.ServerError(resp.code)
                            }
                        )
                    }
                }
            })
        }

    companion object {
        private const val MIN_TIMEOUT_SECONDS = 5L
        private const val MAX_RETRIES = 1
        private const val HEALTH_TIMEOUT_SECONDS = 5L
    }
}
