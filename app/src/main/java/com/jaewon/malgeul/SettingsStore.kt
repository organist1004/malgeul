package com.jaewon.malgeul

import android.content.Context
import android.content.SharedPreferences

/**
 * 앱 설정을 SharedPreferences에 보관하는 래퍼.
 * - serverUrl: 전사 서버의 **베이스 주소** 하나 (예: http://100.64.0.1:8000).
 *   전사·health 경로는 앱이 베이스에서 파생한다 (v0.8.10,
 *   [ServerUrlPolicy]가 유일한 정규화 지점). 종전 전체 전사 URL이
 *   저장돼 있어도 해석 시점에 베이스로 환원되므로 재입력 없이
 *   그대로 동작하고, 다음 저장부터는 베이스만 남는다. 공개 대응
 *   (v0.2.24)부터 기본값은 빈 값이다 — 저장된 값이 없을 때만
 *   기본값이 쓰이므로, 이미 주소를 저장해 둔 기존 사용자는 영향이
 *   없다. 주소가 없는 설치는 첫 실행 설정 안내 대상이 된다. (종전
 *   개인 서버 주소 기본값과 그 마이그레이션은 2026-12-14 소스 공개
 *   준비로 제거 — 릴리스 서명 교체로 기존 설치는 삭제 후 재설치라
 *   보존할 마이그레이션 대상이 없다.)
 * - model: 서버에 함께 보낼 기본 모델 이름 ("turbo" 기본, 정확도 우선 시 "large-v3")
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, value).apply()
        }

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) {
            prefs.edit().putString(KEY_MODEL, value).apply()
        }

    /**
     * UI 언어 수동 선택 (v0.8.7). [AppLocale.LANG_SYSTEM](기본)이면 시스템
     * 로케일을 따르고(한국어면 한국어, 그 외 영어), LANG_EN / LANG_KO면
     * 시스템 판정을 덮는다. 해석 규칙은 [AppLocale] 참조.
     */
    var uiLanguage: String
        get() = prefs.getString(KEY_UI_LANGUAGE, AppLocale.LANG_SYSTEM)
            ?: AppLocale.LANG_SYSTEM
        set(value) {
            prefs.edit().putString(KEY_UI_LANGUAGE, value).apply()
        }

    /** 전사 성공 후 대상 앱의 전송 버튼까지 자동으로 누를지 여부. 기본 켬 — 운전 중 추가 조작 제거가 목적 (2026-11-12 재원씨 지시). */
    var autoSend: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SEND, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_SEND, value).apply()
        }

    /** 연결된 블루투스 통화 장치(이어폰·차량 핸즈프리)가 있으면 그 마이크로 녹음할지 여부. 기본 켬 (2026-11-13 재원씨 요청). 장치가 없거나 실패하면 폰 마이크로 폴백한다. */
    var useBluetoothMic: Boolean
        get() = prefs.getBoolean(KEY_BLUETOOTH_MIC, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BLUETOOTH_MIC, value).apply()
        }

    /** 마지막 녹음에 실제로 쓰인 마이크 소스 (SOURCE_BLUETOOTH / SOURCE_PHONE). 녹음한 적이 없으면 빈 문자열. 녹음 시작 시점에 서비스가 기록하고, 설정 화면이 표시한다 (v0.1.9). */
    var lastRecordingSource: String
        get() = prefs.getString(KEY_LAST_SOURCE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_SOURCE, value).apply()
        }

    /**
     * 마지막 앵커 판정의 진단문 (v0.8.15). 접근성 서비스가 아이콘
     * 위치를 정할 때마다 [DictationAccessibilityService]가 갱신하고,
     * 설정 화면의 상태 카드가 그대로 표시한다 — 실기기에서 위치가
     * 어긋났을 때 스크린샷 한 장으로 판정 근거(bounds·가드 판정·배치
     * 모드·최종 좌표)를 확인하기 위한 계측이다. 평소 표시 동작에는
     * 쓰이지 않는다. 기록이 없으면 빈 문자열.
     */
    var anchorDiagnostics: String
        get() = prefs.getString(KEY_ANCHOR_DIAGNOSTICS, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_ANCHOR_DIAGNOSTICS, value).apply()
        }

    /** 플로팅 버튼 오버레이 표시 여부. 끄면 접근성 서비스가 버튼을 화면에서 내린다. 제어 수단은 앱 설정 화면의 스위치다 (v0.2.0 도입, v0.2.23~v0.2.25에서는 퀵세팅 타일이 유일한 수단이었으나 v0.2.26에서 타일을 제거하고 스위치를 되살렸다). */
    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()
        }

    /**
     * 플로팅 아이콘을 화면 어느쪽 엣지에 붙일지 (v0.8.13). [ICON_SIDE_RIGHT]
     * (기본) 또는 [ICON_SIDE_LEFT]. 아이콘 위치는 절대 좌표로 저장하지
     * 않고 입력 박스 기준 상대 배치로 매번 계산한다 — 종전의 드래그 보정
     * 오프셋(icon_offset_x/y, v0.2.40~v0.8.12)은 폴더블 접힘/펼침에서
     * 위치가 어긋나는 문제로 v0.8.13에서 폐지했다.
     */
    var iconSide: String
        get() = prefs.getString(KEY_ICON_SIDE, ICON_SIDE_RIGHT) ?: ICON_SIDE_RIGHT
        set(value) {
            prefs.edit().putString(KEY_ICON_SIDE, value).apply()
        }

    /**
     * 서버 단어 힌트 목록 (v0.2.23). 줄바꿈으로 이어 붙인 한 문자열로
     * 보관한다 (StringSet은 순서가 보장되지 않아 목록 표시 순서가 흔들린다).
     * 전사 요청 때 [transcribePrompt]로 조립돼 서버에 함께 간다.
     */
    var hintWords: List<String>
        get() = (prefs.getString(KEY_HINT_WORDS, "") ?: "")
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(value) {
            val cleaned = value.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            prefs.edit().putString(KEY_HINT_WORDS, cleaned.joinToString("\n")).apply()
        }

    fun addHintWord(word: String) {
        val w = word.trim()
        if (w.isEmpty()) return
        val current = hintWords
        if (w !in current) hintWords = current + w
    }

    fun removeHintWord(word: String) {
        hintWords = hintWords.filter { it != word }
    }

    /**
     * 전사 요청에 실을 prompt 전문 (v0.2.23). 단어 힌트가 없으면 null —
     * 그 경우 prompt 필드 자체를 보내지 않아, 서버 래퍼가 종전대로 자기
     * 기본 프롬프트를 주입한다. 단어가 있으면 기본 문맥([BASE_PROMPT])에
     * 단어를 이어 붙인 전체를 돌려준다 — 래퍼는 클라이언트 prompt가
     * 있으면 기본 프롬프트 대신 그것을 그대로 whisper-server에 전달하는
     * 규약(inject_prompt)이라, 기본 문맥까지 앱이 포함해야 한다.
     */
    fun transcribePrompt(): String? {
        val words = hintWords
        if (words.isEmpty()) return null
        val hint = "자주 등장하는 단어: " + words.joinToString(", ") + "."
        return if (BASE_PROMPT.isEmpty()) hint else BASE_PROMPT + " " + hint
    }

    /** 설정 변경 리스너 등록/해제 — 접근성 서비스가 overlayEnabled 변화를 실시간으로 반영할 때 쓴다. */
    fun registerChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    /**
     * 설정 화면이 마지막으로 확인한 앱 버전 코드 (v0.2.4). -1이면 아직
     * 기록이 없다. 현재 버전과 다르면 그 사이에 업데이트가 있었다는
     * 뜻이라, 업데이트 직후 접근성 실연결이 죽어 있을 때의 안내 판단에 쓴다.
     */
    var lastSeenVersionCode: Long
        get() = prefs.getLong(KEY_LAST_SEEN_VERSION, -1L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_SEEN_VERSION, value).apply()
        }

    /**
     * 종전 드래그 보정 오프셋(icon_offset_x/y, v0.2.40~v0.8.12)의 잔재
     * 키를 한 번만 제거한다 (v0.8.17). 오프셋 읽기는 v0.8.13의 상대
     * 앵커 도입 때 폐지됐지만, 그 이전 설치의 설정 파일에는 키가
     * 그대로 남아 있다 — v0.8.17의 좌표계 구조 수정(원점 정렬)을
     * 기점으로 잔재를 비워, 이후 어떤 코드도 낡은 오프셋을 다시
     * 읽는 일이 없게 한다. 실행 여부는 전용 플래그로 기억해 두 번
     * 지우지 않는다.
     */
    fun clearLegacyIconOffsetsOnce() {
        if (prefs.getBoolean(KEY_LEGACY_OFFSETS_CLEARED, false)) return
        prefs.edit()
            .remove(LEGACY_KEY_ICON_OFFSET_X)
            .remove(LEGACY_KEY_ICON_OFFSET_Y)
            .putBoolean(KEY_LEGACY_OFFSETS_CLEARED, true)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "dictation_settings"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_MODEL = "model"
        private const val KEY_UI_LANGUAGE = "ui_language"
        private const val KEY_AUTO_SEND = "auto_send"
        private const val KEY_LAST_SOURCE = "last_recording_source"
        private const val KEY_ANCHOR_DIAGNOSTICS = "anchor_diagnostics"
        private const val KEY_LAST_SEEN_VERSION = "last_seen_version_code"
        private const val KEY_HINT_WORDS = "hint_words"

        /** 종전 드래그 보정 오프셋의 잔재 키 (v0.2.40~v0.8.12에 쓰였고 v0.8.13에서 폐지) — v0.8.17에서 한 번만 제거한다. */
        private const val LEGACY_KEY_ICON_OFFSET_X = "icon_offset_x"
        private const val LEGACY_KEY_ICON_OFFSET_Y = "icon_offset_y"
        private const val KEY_LEGACY_OFFSETS_CLEARED = "legacy_icon_offsets_cleared"

        /**
         * 전사 프롬프트의 기본 문맥 (v0.2.23). 공개 빌드에서는 비워 둔다 —
         * 개인 문맥은 소스에 박지 않고 사용자 단어 힌트로 등록해 쓴다.
         * 접근성 서비스의 프롬프트 에코 판정 기준도 이 상수를 쓰므로,
         * 비어 있으면 에코 판정은 그 항목만 비활성이 된다.
         */
        const val BASE_PROMPT = ""

        /** 오버레이 토글 키 — 설정 화면·접근성 서비스 리스너가 문자열로 대조하므로 공개 상수로 둔다. */
        const val KEY_OVERLAY_ENABLED = "overlay_enabled"

        /** 아이콘 엣지 위치 키·값 (v0.8.13) — 접근성 서비스 리스너가 변경을 대조하므로 공개 상수로 둔다. */
        const val KEY_ICON_SIDE = "icon_side"
        const val ICON_SIDE_RIGHT = "right"
        const val ICON_SIDE_LEFT = "left"

        /** 블루투스 마이크 토글 키 — 접근성 서비스 리스너가 예열 시작/해제를 대조하므로 공개 상수로 둔다 (v0.2.2). */
        const val KEY_BLUETOOTH_MIC = "bluetooth_mic"

        const val SOURCE_BLUETOOTH = "bluetooth"
        const val SOURCE_PHONE = "phone"

        /**
         * 서버 URL 기본값 (v0.2.24~): 빈 값. 공개 빌드에는 특정 개인의
         * 서버 주소를 기본값으로 박지 않는다. 저장된 값이 있는 사용자는
         * 이 기본값을 보지 않는다.
         */
        const val DEFAULT_SERVER_URL = ""

        const val MODEL_TURBO = "turbo"
        const val MODEL_REGULAR = "large-v3"

        /**
         * Cohere Transcribe 2.0 (v0.8에서 세 번째 선택지로 추가, 기본값은
         * Turbo 유지). Whisper 계열이 아니라 서버 래퍼에 Cohere 추론
         * 경로가 있어야 동작한다 — 래퍼가 아직 지원하지 않으면 서버가
         * 오류로 응답하고, 그 실패는 전사 기록에 남아 사유가 표시된다.
         */
        const val MODEL_COHERE = "cohere"
        const val DEFAULT_MODEL = MODEL_TURBO
    }
}
