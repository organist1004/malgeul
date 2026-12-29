package com.jaewon.malgeul

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt
import kotlin.math.abs

/**
 * 플로팅 버튼 + 텍스트 삽입을 담당하는 접근성 서비스.
 *
 * 흐름 (토글 방식, 2026-11-15 재원씨 사양): 버튼을 한 번 누르면 녹음 시작 + 햅틱,
 * 손을 떼도 녹음은 계속되고, 다시 한 번 누르면 녹음 종료 + 햅틱
 * → 서버 전사 → 포커스된 입력창에 클립보드 + ACTION_PASTE로 삽입
 * → 잠시 뒤 사용자의 원래 클립보드를 복원.
 * 녹음 중에 버튼을 길게 누르면 녹음을 버리고 전송하지 않는다(취소 안전장치).
 * 종전의 홀드 방식(누르고 있는 동안만 녹음)은 운전 중 손가락이 미끄러져
 * 녹음 전체가 날아가는 일이 잦아 폐기했다.
 * 삽입 방식은 기존 입력 내용을 보존하기 위해 초안의 ACTION_PASTE 방식을 유지한다.
 */
class DictationAccessibilityService : AccessibilityService() {

    override fun attachBaseContext(base: Context) {
        // UI 언어 (v0.8.7): 오버레이 레이아웃 등 서비스 리소스도 적용
        // 언어로 고정한다 (AppLocale 참조). 단, 토스트·오류 문구는 설정이
        // 도중에 바뀌어도 따라가도록 호출 시점에 uiString으로 새로 해석한다.
        super.attachBaseContext(AppLocale.wrap(base))
    }

    /**
     * UI 문자열을 현재 적용 언어로 해석한다 (v0.8.7). 서비스는 앱 화면에서
     * 언어를 바꿔도 재시작되지 않으므로, attach 시점 컨텍스트가 아니라
     * 호출 시점에 새로 감싼 컨텍스트로 읽는다.
     */
    private fun uiString(resId: Int, vararg args: Any): String =
        AppLocale.wrap(this).getString(resId, *args)

    private var windowManager: WindowManager? = null
    private lateinit var floatingView: View
    private lateinit var sourceLabel: TextView
    private lateinit var buttonContainer: FrameLayout
    private lateinit var micIcon: ImageView

    // 플로팅 버튼 표시 (v0.8.14, 2026-12-23 재원씨 확정 사양 — v0.8.13의
    // "상시 표시" 해석을 실기기 피드백으로 바로잡은 것):
    // - overlayEnabled가 꺼져 있으면 오버레이 자체를 내린다. 제어 수단은
    //   앱 설정 화면의 스위치다 (v0.2.26에서 퀵세팅 타일을 제거하고
    //   설정 스위치를 되살렸다 — v0.2.23~v0.2.25에서는 타일이 유일한
    //   수단이었다).
    // - 아이콘은 **편집 가능한 입력 필드에 포커스가 있을 때만** 보인다.
    //   "상시 표시"란 이 전제 안에서의 얘기다 — 포커스가 남아 있는 동안은
    //   키보드를 내려도(기존 메시지를 확인하는 중에도) 아이콘이 입력 박스
    //   기준 앵커 자리에 남아 있어 바로 녹음을 재개할 수 있다. 포커스가
    //   입력 필드를 떠나면 아이콘은 사라진다(분리 대기 자리에 남기지
    //   않는다). v0.8.13이 HideIcon을 분리 대기 표시로 실행해 포커스 없는
    //   화면 구석에 아이콘이 잔류하던 결함의 교정이다. 단, 녹음·세션
    //   진행 중(ACTIVE)에는 상태 기계가 액션을 내지 않으므로 포커스가
    //   잠시 빠져도 세션이 끝날 때까지 아이콘이 유지된다.
    // - 우리 앱 화면과 런처(홈 화면)에서는 종전대로 띄우지 않는다
    //   (v0.2.31의 억제 규칙 유지 — [iconSuppressed]).
    // - 포커스 연동 상태 기계(FocusLinkStateMachine)의 HideIcon 액션은
    //   NO_FOCUS 전이에서만 나오며, 이 클래스는 이를 실제 숨김으로
    //   실행한다. 필드에 포커스가 있는데 bounds만 얻지 못한 경우에
    //   한해 분리 대기 자리([anchorIconDetached])를 폴백으로 쓴다.
    private var overlayAttached = false

    /**
     * 우리 앱 화면·런처가 앞에 있어 아이콘 자체를 띄우지 않는 상태
     * (v0.2.31 억제 규칙). 포커스 없음(v0.8.14)과 함께 아이콘을
     * 숨기는 두 가지 사유 중 하나다.
     * refreshFocusedField가 현재 창의 패키지로 갱신한다.
     */
    private var iconSuppressed = false

    /**
     * 제스처를 삼킬지(녹음·이동으로 이어지지 않게 할지) 여부.
     * 축소 탭이 복귀 전용이던 시절의 플래그로, code 16부터는 어떤 분기도
     * true로 설정하지 않는다 — 터치 분기 구조는 그대로 두고 상시 false로 둔다.
     */
    private var swallowGesture = false

    private val idleHandler = Handler(Looper.getMainLooper())

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SettingsStore.KEY_OVERLAY_ENABLED) {
                idleHandler.post { applyOverlayEnabled() }
            } else if (key == SettingsStore.KEY_ICON_SIDE) {
                idleHandler.post { reanchorIcon() }
            } else if (key == SettingsStore.KEY_BLUETOOTH_MIC) {
                idleHandler.post { applyBluetoothMicToggle() }
            }
        }

    /**
     * 블루투스 마이크 토글 변화를 예열에 반영한다 (v0.2.2): 켜지면 버튼이
     * 떠 있는 동안 링크를 미리 열어 두고, 꺼지면 예열을 해제한다.
     */
    private fun applyBluetoothMicToggle() {
        if (!::settingsStore.isInitialized) return
        if (settingsStore.useBluetoothMic) {
            if (overlayAttached) BluetoothAudioRouter.preWarm(this)
        } else {
            BluetoothAudioRouter.releaseWarm(this)
        }
    }

    private lateinit var settingsStore: SettingsStore
    private lateinit var apiClient: WhisperApiClient
    private val audioRecorder = AudioRecorder()

    // 전사 큐 + 히스토리 (v0.8): 녹음이 끝나면 바로 전사하지 않고 큐에
    // 넣어 한 건씩 순차 처리한다. 기록은 TranscriptionStore가 파일로
    // 보관해, 실패한 건도 오디오와 함께 남아 재전사가 가능하다.
    private lateinit var transcriptionStore: TranscriptionStore
    private lateinit var waveformView: WaveformView

    private data class TranscribeJob(
        val entryId: Long,
        val audioFile: File,
        val durationSeconds: Int,
        /** 신선한 녹음은 stopDictation이 계산해 넘기고, 복구된 건은 null — 처리 시점에 계산한다. */
        val energy: RecordingEnergy?,
    )

    private val transcribeQueue = ArrayDeque<TranscribeJob>()
    private var transcribeWorkerRunning = false

    /** 전사 큐가 돌고 있는 동안 true — 플로팅 아이콘의 파형 표시 판단. */
    @Volatile
    private var transcribeBusy = false

    private val exceptionHandler = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "코루틴 예외", e)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private var recording = false
    private var recordStartTime: Long = 0

    // 블루투스 라우팅은 SCO 연결 확인까지 시간이 걸리는 비동기 과정이라(v0.1.10)
    // "라우팅 대기 중" 상태가 따로 있다. 대기 중에 다시 탭하면
    // 녹음을 시작하지 않고 라우팅만 되돌린다.
    private var routingPending = false
    private var abandonPendingRoute = false

    // 시작 안내 음성("Recording", 설희 목소리) 피드백 (v0.2.1, 2026-11-17 재원씨 요청).
    // 안내 음성을 먼저 끝까지 재생한 뒤에야 AudioRecord를 시작한다 — 안내
    // 음성이 마이크에 들어가 전사되는 것을 막기 위해서다. 재생 대기 중에
    // 다시 탭하면 라우팅 대기와 같은 방식으로 시작을 취소한다.
    // 종료 때는 녹음을 먼저 완전히 멈춘 뒤 "End" 음성을 재생한다.
    //
    // v0.2.3 상태 기반 순서 (2026-11-18 재원씨 확정): 블루투스 마이크를 쓸
    // 때는 ① 라우터가 SCO 채널을 열고 ② 연결 확립 신호(SCO_AUDIO_STATE_
    // CONNECTED)까지 확인한 뒤에야 ③ 안내 음성을 그 확정된 통신 채널로
    // 재생하고 ④ 재생이 끝나면 녹음을 시작한다. 종전에는 안내 음성이
    // 미디어 스트림으로 재생돼, 통신 채널과 별개인 출력 경로가 열리는
    // 동안 첫 음절이 잘리거나(폴드6 이어셋) 차량 스피커로 아예 나가지
    // 않는(폴드8 EV6 첫 연결) 일이 있었다. 고정 지연으로 메우는 방식은
    // 기기마다 채널이 열리는 속도가 달라 재원씨가 기각했다 — 신호 확인이
    // 근본 대책이고, 대기의 상한은 라우터의 타임아웃이 맡는다.
    private var startCuePending = false
    private var abandonStartCue = false
    private var startCuePlayer: MediaPlayer? = null

    /** 통신 채널 프리롤 재생용 AudioTrack (v0.2.4) — MediaPlayer 경로와 번갈아 쓰인다. */
    private var startCueTrack: AudioTrack? = null
    private var startCueTimeoutRunnable: Runnable? = null
    private var endCuePlayer: MediaPlayer? = null

    // 포커스 연동 (v0.2.26): 판정 상태 기계와, 지금 포커스된 필드의
    // bounds 스냅샷(아이콘 위치 결정용). 필드 키 자체는 상태 기계가
    // focusedFieldKey로 들고 있다.
    private val focusLink = FocusLinkStateMachine()
    private var focusedFieldBounds: Rect? = null

    /**
     * 아이콘 앵커 기준 영역 (v0.2.29). 편집 필드 자체가 아니라 그
     * 필드를 감싼 입력 바(부모 컨테이너)의 영역 — 바 오른쪽 끝의
     * 마이크·전송 아이콘 위가 앵커 자리다. 적합한 부모가 없으면
     * 필드 영역과 같다.
     */
    private var focusedAnchorBounds: Rect? = null

    /** 포커스 필드 노드의 클래스명 — 앵커 진단 표시용 (v0.8.15). */
    private var focusedFieldClassName: String? = null

    /**
     * [focusedAnchorBounds]를 제공한 노드의 클래스명 — 앵커 진단
     * 표시용 (v0.8.15). 바 컨테이너를 찾지 못해 필드 영역 복사본이
     * 들어간 경우에는 필드의 클래스명과 같다.
     */
    private var focusedAnchorClassName: String? = null

    /** [focusedAnchorBounds]가 필드 복사본이 아닌 실제 바 컨테이너인지 — 앵커 진단의 소스 표기용 (v0.8.15). */
    private var focusedAnchorIsBar: Boolean = false

    /** 포커스 필드가 속한 앱 패키지 — 앵커 진단 표시용 (v0.8.15). */
    private var focusedFieldPackage: String? = null

    /**
     * 마지막 앵커 시도의 실패 사유 메모 (v0.8.15). 앵커를 걸지 못한
     * 채 폴백으로 물러날 때 진단 문구의 verdict에 이어 붙는다.
     */
    private var lastAnchorAttemptNote: String = ""

    /**
     * 마지막 앵커가 노린 버튼 아래쪽 끝의 화면 좌표 (v0.8.16).
     * 적용 뒤 실측 보정([scheduleAnchorCorrection])의 목표값이다.
     * 앵커가 새로 걸릴 때마다 갱신되고, 숨김·분리·임시 위치에서는
     * 비운다(null) — 보정은 앵커 자리에서만 의미가 있다.
     */
    private var anchorTargetButtonBottom: Int? = null

    /** 실측 보정의 연속 적용 횟수 — 진동·무한 루프 방지용 상한 카운터 (v0.8.16). */
    private var anchorCorrectionCount: Int = 0

    /**
     * 마지막으로 실측 보정을 적용한 상태의 서명 (v0.8.17 진동 차단).
     * 서명은 필드 키 + 키보드 상단 + 앵커 목표(버튼 하단)로 만든다.
     * 보정이 한 번 적용된 상태에서는, 같은 서명의 재평가·재보정을
     * 전부 차단한다 — v0.8.16 실기기에서 보정 → 레이아웃 이벤트 →
     * 재앵커(카운터 리셋) → 재보정이 반복되며 버튼이 계속 미끄러지듯
     * 흔들린 것의 재발 방지다. 서명은 필드가 바뀌거나 포커스를
     * 잃으면 비워진다.
     */
    private var lastCorrectedSignature: String? = null

    /** [lastCorrectedSignature] 상태에서 보정이 확정한 창의 y (v0.8.17). */
    private var lastCorrectedY: Int? = null

    /**
     * 마지막으로 창 시스템에 실제로 적용한 레이아웃 키 (v0.8.17).
     * (x, y, 측정 너비, 측정 높이)가 전부 같으면 [refreshOverlayLayout]이
     * updateViewLayout을 건너뛴다 — 같은 좌표의 재적용은 위치를
     * 바꾸지 않으면서 레이아웃 이벤트만 다시 일으켜 진동의 연료가
     * 되기 때문이다. 직접 updateViewLayout을 부르는 경로(드래그·
     * 초기 배치)도 적용 뒤 이 키를 함께 갱신한다.
     */
    private var lastAppliedLayoutKey: List<Int>? = null

    /**
     * 앵커 진단 문구의 구성 요소 (v0.8.16에서 필드로 분리). 적용 직후
     * 기록과, 레이아웃 뒤 실측 보정이 덧붙이는 기록이 같은 문구를
     * 공유해야 해서, [recordAnchorDiagnostics]가 요소만 저장하고
     * 실제 문구는 [renderAnchorDiagnostics]가 조립한다.
     */
    private var diagSource: String = "-"
    private var diagBounds: Rect? = null
    private var diagVerdict: String = "-"
    private var diagDecision: AnchorMath.Decision? = null
    private var diagFallbackRef: String? = null

    /** 마지막 앵커 판정 시점의 측정값 — 진단의 'view:' 줄용 (v0.8.16). */
    private var diagViewWidth: Int = 0
    private var diagViewHeight: Int = 0
    private var diagButtonInset: Int = 0
    private var diagButtonHeight: Int = 0

    /**
     * 레이아웃 뒤 실측 줄 (v0.8.16). 보정 패스가 적용 후
     * getLocationOnScreen으로 읽은 창·버튼의 실제 위치와 보정량을
     * 남긴다 — 다음 검증에서 params.y와 실제 위치의 차이를 한 번에
     * 읽을 수 있게 하는 것이 목적이다.
     */
    private var diagPostLayout: String? = null
    /** 최근 하강/상승·앵커 재확정 스냅샷 및 판정 상세 누적 로그 (최대 50건, v0.9.12). */
    private val anchorDiagnosticsLog = AnchorDiagnosticsLog()
    /** 진단문 parents: 항목용 최근 상위 노드 체인 (최대 5단계, v0.9.11). */
    private var diagParents: List<String> = emptyList()
    /** 직전 edgeAnchoredX() 진단 메타 (v0.9.12 판정 누적 기록용). */
    private var diagFormMode: String = "-"
    private var diagIsBar: Boolean = false
    private var diagFallbackUsed: Boolean = false

    /**
     * 활성 창의 영역. v0.2.35~v0.8.12에서는 아이콘 위치의 1차 기준
     * (창 모서리 기준 앵커)이었으나, v0.8.13의 입력 박스 기준 상대
     * 배치에서는 앵커가 직접 쓰지 않는다 — 포커스 추적 기록으로만
     * 남겨 둔다. v0.8.15부터는 분리 대기 폴백의 기준 하단(창 하단)
     * 으로도 쓴다.
     */
    private var focusedWindowBounds: Rect? = null

    // 아이콘 드래그 판정용 시작점 (v0.2.40). v0.8.13부터 드래그는
    // 위치를 저장하지 않는다 — 끌기 시작하면 세션을 취소하는 안전
    // 판정만 남기고, 손을 떼면 상대 앵커 자리로 되돌린다.
    private var dragStartRawX: Float = 0f
    private var dragStartRawY: Float = 0f
    private var dragStartParamsX: Int = 0
    private var dragStartParamsY: Int = 0
    private var draggingNow: Boolean = false
    private var prepTimeoutRunnable: Runnable? = null

    // 창 내용 변경 이벤트는 연속으로 쏟아질 수 있어, 포커스 재평가를
    // 하나로 합쳐 짧게 미뤄 실행한다 (v0.2.27 필드 추종).
    private var lastReevalTriggerSource: String = "init"
    private val contentReevalRunnable = Runnable { refreshFocusedField("content") }

    // 창 구성 변경 이벤트(키보드 개폐·분할화면 전환 등)도 전환 도중
    // 연속으로 올 수 있어, 재평가를 하나로 합쳐 짧게 미뤄 실행한다
    // (v0.8.17 — 전환이 끝난 bounds로 한 번만 앵커를 다시 맞춘다).
    private val clickReevalRunnable = Runnable { refreshFocusedField("click") }
    private var windowsReevalPending: Boolean = false
    private var lastObservedKeyboardTop: Int? = null
    private val windowsChangedReevalRunnable = Runnable {
        windowsReevalPending = false
        refreshFocusedField(lastReevalTriggerSource)
    }
    /**
     * 키보드 내림 애니메이션 종료 후 최종 하단 캡슐 bounds로 다단계 재확정 (v0.9.8).
     * Fold6 One UI 등에서 320ms보다 늦게 끝나는 하강/리레이아웃을 덮기 위해
     * 150ms(기본 창 변경) + 320ms(1차 정착) + 550ms(2차 정착) 시퀀스로
     * 캐시를 비우고 신선한 노드를 다시 읽어 최종 Y 및 우측 끝 X를 확정한다.
     */
    private val imeDropSettleRunnable1 = Runnable {
        refreshFocusedField("ime_drop_settle_320", forceFresh = true)
    }
    private val imeDropSettleRunnable2 = Runnable {
        refreshFocusedField("ime_drop_settle_550", forceFresh = true)
    }

    // 지금 아이콘에 적용돼 있는 외형이 대기(WAITING) 형태인지 (v0.2.27).
    // 레이아웃 기본값은 사용 중 형태(불투명 남색)이므로 false로 시작하고,
    // applyIconAppearance가 상태와 어긋날 때만 뷰를 건드려 전이 시점에
    // 정확히 한 번씩만 전환되게 한다.
    private var iconShowsWaitingAppearance = false

    // 말글이 삽입한 텍스트로 생기는 텍스트 변경 이벤트를 타이핑 가드로
    // 오인하지 않기 위한 유예 마감 (insertText가 설정한다). 삽입은 녹음
    // 종료 뒤에만 일어나 준비 단계와 겹치지 않지만, 안전장치로 둔다.
    private var selfInsertGuardUntilMs = 0L

    // 자동 전송 probe용 삽입 대상 기억 (v0.2.11): 마지막으로 삽입이 확인된
    // 입력란의 화면 위치·패키지·전사문. 새 트리에서 텍스트가 비어 보이는
    // 앱(2026-11-19 실측: EditText len=0)에서도, 같은 위치의 입력란이면
    // 삽입 확인을 근거로 그 칸이 대상임을 판정하기 위해 남긴다.
    private var lastInsertBounds: Rect? = null
    private var lastInsertPackage: String? = null
    private var lastInsertText: String? = null

    // 토글 녹음 상태 (2026-11-15): 지금 닿은 터치가 녹음을 시작한 터치인지,
    // 그리고 그 터치의 롱프레스로 이미 취소 처리가 끝났는지를 구분한다.
    // 시작 터치의 ACTION_UP은 무시(녹음 계속)되고, 녹음 중의 다음 터치는
    // 탭 = 종료+전송, 롱프레스 = 취소로 동작한다.
    private var touchStartedRecording = false
    private var longPressFired = false
    private val longPressCancelRunnable = Runnable { onLongPressCancel() }

    private var layoutParams: WindowManager.LayoutParams? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 실연결(liveness)의 기준점 (v0.2.4): 시스템이 이 서비스를 실제로
        // 바인딩해 연결했을 때만 인스턴스가 잡힌다. 설정 등록값만으로는
        // 업데이트 뒤에 남는 좀비 상태(표시는 켜짐·연결은 사망)를 가릴 수
        // 없어, MainActivity의 권한 상태 표시와 자동 전송 전 확인이 이
        // 인스턴스 유무로 판단한다.
        liveInstance = this
        settingsStore = SettingsStore(applicationContext)
        // 좌표계 구조 수정(v0.8.17)에 맞춰, 종전 드래그 보정 오프셋의
        // 잔재 키를 한 번만 정리한다 — v0.8.13에서 읽기를 폐지했지만
        // 기존 설치의 설정 파일에는 키 자체가 남아 있을 수 있다.
        settingsStore.clearLegacyIconOffsetsOnce()
        apiClient = WhisperApiClient(settingsStore)
        transcriptionStore = TranscriptionStore(applicationContext)
        setupFloatingButton()
        // 전사 큐 복구 (v0.8): 이전 실행에서 끝나지 못한 건(대기·전사 중)이
        // 오디오와 함께 남아 있으면 큐에 다시 넣어 이어서 처리한다.
        try {
            for (entry in transcriptionStore.recoverOnStartup()) {
                val path = entry.audioPath ?: continue
                enqueueTranscription(entry.id, File(path), entry.durationSec, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "전사 큐 복구 실패", e)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingButton() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm
        floatingView = LayoutInflater.from(this).inflate(R.layout.layout_floating_button, null)
        sourceLabel = floatingView.findViewById(R.id.tvSourceLabel)
        buttonContainer = floatingView.findViewById(R.id.btnMicContainer)
        micIcon = floatingView.findViewById(R.id.ivMic)
        waveformView = floatingView.findViewById(R.id.waveform)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 좌표 원점 정렬 (v0.8.17, 설화씨 소스 검토 반영).
            // getBoundsInScreen은 상태바·컷아웃을 포함한 화면 최상단을
            // y=0으로 돌려주는데, 이 플래그들이 없으면 창의 params.y=0이
            // 상태바 아래에서 시작해 앵커 계산이 통째로 그만큼(실측
            // 80~130px) 아래로 밀렸다. 창이 화면 전체 좌표계에 놓이도록
            // 명시해 두 좌표계의 원점을 일치시킨다.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 인셋을 창 배치에서 빼지 않는다 — 좌표는 화면 경계
                // ([currentScreenBounds]) 기준으로만 다룬다.
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            x = 0
            y = 0
        }
        layoutParams = params

        floatingView.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    longPressFired = false
                    // 드래그 판정용 시작점 기록 (v0.2.40).
                    draggingNow = false
                    dragStartRawX = event.rawX
                    dragStartRawY = event.rawY
                    dragStartParamsX = layoutParams?.x ?: 0
                    dragStartParamsY = layoutParams?.y ?: 0
                    if (recording || routingPending || startCuePending) {
                        // 녹음(또는 라우팅·시작 안내 대기) 중의 두 번째 터치 — 손을 떼면
                        // 종료+전송, 길게 누르고 있으면 취소로 처리한다.
                        swallowGesture = false
                        touchStartedRecording = false
                        idleHandler.postDelayed(
                            longPressCancelRunnable, LONG_PRESS_CANCEL_MS
                        )
                    } else {
                        // 토글 시작: 누르는 즉시 녹음을 시작하고, 손을 떼도
                        // 녹음은 계속된다 (ACTION_UP에서 멈추지 않는다).
                        // 포커스 연동 대기 상태에서 탭한 경우도 같은 경로다 —
                        // 상태 기계에 수동 시작을 알려 준비 상태로 옮겨 둔다.
                        swallowGesture = false
                        touchStartedRecording = true
                        focusLink.onPreparationStarted()
                        if (focusLink.state == FocusLinkStateMachine.State.PREPARING) {
                            armPrepTimeout()
                        }
                        // 수동 시작은 상태 기계 액션을 거치지 않는 전이라
                        // 외형 동기화를 여기서도 한 번 맞춘다 (v0.2.27).
                        applyIconAppearance()
                        startDictation()
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // 드래그 이동 (v0.2.40): 일정 거리 이상 끌면 이동으로
                    // 판정하고, 이 터치로 시작된 세션이 있으면 취소한다 —
                    // 위치 조정 의도를 녹음으로 오인하지 않기 위해서다.
                    // v0.8.13부터 끌기 중의 이동은 임시 표시일 뿐 위치로
                    // 저장되지 않고, 손을 떼면 상대 앵커 자리로 되돌아간다
                    // (절대 좌표 저장 폐지).
                    val params = layoutParams
                    if (params != null) {
                        val dx = event.rawX - dragStartRawX
                        val dy = event.rawY - dragStartRawY
                        val threshold = 16 * resources.displayMetrics.density
                        if (!draggingNow &&
                            (Math.abs(dx) > threshold || Math.abs(dy) > threshold)
                        ) {
                            draggingNow = true
                            idleHandler.removeCallbacks(longPressCancelRunnable)
                            if (touchStartedRecording) {
                                touchStartedRecording = false
                                if (routingPending) abandonPendingRoute = true
                                if (startCuePending) abandonStartCue = true
                                if (recording) cancelDictation()
                            }
                            swallowGesture = true
                        }
                        if (draggingNow) {
                            val (vw, vh) = measureOverlaySize()
                            params.x = clampButtonX(
                                dragStartParamsX + dx.toInt(), vw
                            )
                            params.y = clampButtonY(
                                dragStartParamsY + dy.toInt(), vh
                            )
                            windowManager?.updateViewLayout(floatingView, params)
                            // 직접 적용한 좌표도 레이아웃 키에 반영해
                            // 둔다 (v0.8.17 — [refreshOverlayLayout]의
                            // 동일 적용 건너뜀이 낡은 키로 오판하지
                            // 않게).
                            lastAppliedLayoutKey = listOf(params.x, params.y, vw, vh)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    idleHandler.removeCallbacks(longPressCancelRunnable)
                    if (draggingNow) {
                        // 드래그 종료 — 위치는 저장하지 않고 현재 맥락의
                        // 상대 앵커 자리로 되돌린다 (v0.8.13).
                        draggingNow = false
                        swallowGesture = false
                        touchStartedRecording = false
                        reanchorIcon()
                    } else if (swallowGesture) {
                        swallowGesture = false
                    } else if (longPressFired) {
                        // 길게 눌러 이미 취소가 끝났다 — 떼는 동작은 아무것도
                        // 하지 않는다 (전송으로 이어지면 안 됨).
                        longPressFired = false
                    } else if (touchStartedRecording) {
                        // 시작 터치를 떼는 것뿐 — 토글이 켜진 채 녹음이 계속된다.
                        touchStartedRecording = false
                    } else if (recording) {
                        stopDictation()
                    } else if (routingPending) {
                        // 라우팅이 끝나기 전에 다시 탭했다 — 시작 자체를 취소한다.
                        abandonPendingRoute = true
                    } else if (startCuePending) {
                        // 시작 안내 음성이 끝나기 전에 다시 탭했다 — 시작 자체를 취소한다.
                        abandonStartCue = true
                    }
                    true
                }
                else -> false
            }
        }
        settingsStore.registerChangeListener(prefsListener)
        if (settingsStore.overlayEnabled) {
            attachFloatingView()
        }
    }

    /** 오버레이를 화면에 붙인다 (이미 붙어 있으면 아무것도 하지 않음). */
    private fun attachFloatingView() {
        val wm = windowManager ?: return
        val params = layoutParams ?: return
        if (overlayAttached) return
        try {
            wm.addView(floatingView, params)
            overlayAttached = true
            // 새로 붙은 창에는 레이아웃 키 기록이 없다 (v0.8.17).
            lastAppliedLayoutKey = null
        } catch (e: Exception) {
            Log.w(TAG, "플로팅 뷰 추가 실패", e)
            return
        }
        // 임시 기본 위치(설정된 쪽 엣지의 하단)에 둔다 — 이후 위치는
        // 입력 박스 기준 상대 앵커가 정한다.
        floatingView.post { placeButtonInitially() }
        // 표시 여부 (v0.8.14): 아이콘은 편집 필드에 포커스가 있을 때만
        // 보인다. 붙인 직후에는 숨긴 채로 두고, refreshFocusedField가
        // 포커스된 필드를 확인하면 ShowIcon 경로(showFocusIcon)가
        // 앵커 자리에 띄운다. 우리 앱·런처 억제 판정도 같은 경로가 맡는다.
        floatingView.visibility = View.GONE
        floatingView.post {
            applyIconAppearance()
            refreshFocusedField()
        }
        // 버튼이 떠 있는 동안 블루투스 링크를 예열해 둔다 (v0.2.2) —
        // 녹음 시작 시 SCO 연결 대기를 없애기 위해서다. 토글이 꺼져 있거나
        // 기기가 없으면 라우터가 조용히 물러난다.
        if (::settingsStore.isInitialized && settingsStore.useBluetoothMic) {
            BluetoothAudioRouter.preWarm(this)
        }
    }

    /** 오버레이를 화면에서 내린다. 녹음 중이면 녹음부터 버린다. */
    private fun detachFloatingView() {
        if (!overlayAttached) return
        if (recording || routingPending) {
            cancelDictation()
        }
        // 버튼이 내려가면 예열도 함께 해제한다 (v0.2.2).
        BluetoothAudioRouter.releaseWarm(this)
        // 포커스 연동 상태도 비운다 — 다시 붙을 때는 포커스 진입부터 새로 시작한다.
        disarmPrepTimeout()
        focusLink.reset()
        anchorTargetButtonBottom = null
        lastCorrectedSignature = null
        lastCorrectedY = null
        lastAppliedLayoutKey = null
        iconSuppressed = false
        focusedFieldBounds = null
        focusedAnchorBounds = null
        focusedWindowBounds = null
        focusedFieldClassName = null
        focusedAnchorClassName = null
        focusedAnchorIsBar = false
        focusedFieldPackage = null
        try {
            windowManager?.removeView(floatingView)
        } catch (e: Exception) {
            Log.w(TAG, "플로팅 뷰 제거 실패", e)
        }
        overlayAttached = false
    }

    /** 설정 화면 스위치에서 바뀐 overlayEnabled를 화면에 반영한다. */
    private fun applyOverlayEnabled() {
        if (!::floatingView.isInitialized) return
        if (settingsStore.overlayEnabled) {
            attachFloatingView()
        } else {
            detachFloatingView()
        }
    }

    /**
     * 포커스 연동 상태 기계의 액션을 실행한다 (v0.2.26). 기계는 판정만
     * 하고 실제 표시·준비 시작/중단은 여기서 한다. 준비 타임아웃은
     * PREPARING 상태일 때만 유지되게, 전이 뒤 상태로 맞춘다.
     */
    private fun applyFocusActions(actions: List<FocusLinkStateMachine.Action>) {
        for (action in actions) {
            when (action) {
                is FocusLinkStateMachine.Action.ShowIcon -> showFocusIcon()
                // 표시 사양 (v0.8.14): 상태 기계의 HideIcon은 NO_FOCUS
                // 전이(포커스된 편집 필드가 없음)에서만 나오므로, 실제로
                // 숨김으로 실행한다. v0.8.13이 분리 대기 아이콘으로 전환해
                // 포커스 없는 화면에 아이콘이 잔류하던 결함의 교정 지점.
                FocusLinkStateMachine.Action.HideIcon -> hideIcon()
                FocusLinkStateMachine.Action.BeginPreparation -> {
                    // v0.2.39 (재원씨 지적): 포커스만으로 녹음을 시작하지
                    // 않는다 — 파일명 수정처럼 받아쓰기 의도가 없는 입력
                    // 에서까지 녹음이 걸리는 빈도가 너무 높았다. 포커스
                    // 에서는 블루투스 예열만 하고 대기 상태로 내리고,
                    // 녹음은 아이콘을 눌렀을 때만 시작한다.
                    BluetoothAudioRouter.preWarm(this)
                    applyFocusActions(focusLink.onPreparationEndedWithoutRecording())
                }
                FocusLinkStateMachine.Action.AbortPreparation -> abortFocusPreparation()
            }
        }
        if (focusLink.state != FocusLinkStateMachine.State.PREPARING) {
            disarmPrepTimeout()
        }
        applyIconAppearance()
    }

    /**
     * 아이콘 외형을 포커스 연동 상태에 맞춘다 (v0.2.27, 투명도는 v0.8.13).
     *
     * - WAITING·NO_FOCUS(준비·녹음 세션이 없음): 대기 외형 — 이중 톤
     *   원반(floating_waiting_bg: 어두운 바깥 테두리 #1A1A1A + 투명 채움 +
     *   흰 안쪽 테두리)에 마이크 글리프 어두운 틴트
     *   ([WAITING_GLYPH_COLOR]), 그리고 오버레이 전체를 반투명
     *   ([WAITING_ICON_ALPHA])하게 흐릿하게 둔다. v0.8.15까지의
     *   '투명 채움 + 흰 테두리 + 흰 글리프'는 흰 배경 앱(페이스북
     *   등)에서 alpha와 겹쳐 거의 보이지 않아 v0.8.16에서 이중 톤으로
     *   바꿨다 — 흐릿함(0.45)은 유지하되 밝은·어두운 배경 양쪽에서
     *   실루엣과 글리프가 읽히게 한다. NO_FOCUS에서는 v0.8.14부터
     *   아이콘 자체가 숨겨져 있어 외형은 보이지 않지만, 판정 자체는
     *   같은 대기 외형으로 유지한다.
     * - PREPARING·ACTIVE(준비 시작~녹음~전사·삽입 종료): 사용 중 외형 —
     *   불투명 남색 원(floating_button_bg)에 틴트 해제, 투명도 1.0.
     *
     * 상태 기계의 WAITING·ACTIVE 전이 중에는 빈 액션 목록을 돌려주는
     * 경우가 있어(준비 정산·세션 종료 통지) 액션 단위가 아니라 전이 뒤
     * 상태와 대조하는 방식으로 연결했다. 이미 맞는 외형이면 뷰를 건드리지
     * 않으므로, 전이 시점에 정확히 한 번씩만 전환된다.
     */
    private fun applyIconAppearance() {
        if (!::buttonContainer.isInitialized || !::micIcon.isInitialized) return
        // 전사 중 파형 (v0.8): 큐가 도는 동안은 마이크 대신 파형을 보인다.
        // 작은 아이콘에서도 전사 중임이 읽히도록, 상태 전이(대기 마이크 →
        // 녹음 → 파형 → 완료 후 마이크 복귀)가 플로팅 안에서 완결된다.
        // 전사 표시는 대기 외형보다 먼저 맞춘다 — 아이콘이 떠 있는
        // 동안(포커스 유지 중)의 전사 진행이 바로 읽혀야 하기 때문이다.
        if (transcribeBusy && ::waveformView.isInitialized) {
            buttonContainer.setBackgroundResource(R.drawable.floating_button_bg)
            floatingView.alpha = ACTIVE_ICON_ALPHA
            micIcon.visibility = View.GONE
            if (waveformView.visibility != View.VISIBLE) {
                waveformView.visibility = View.VISIBLE
                waveformView.startAnimation()
            }
            iconShowsWaitingAppearance = false
            return
        }
        // 파형이 떠 있었다면 내리고 마이크를 되돌린 뒤 아래 외형을 다시 맞춘다.
        if (::waveformView.isInitialized && waveformView.visibility == View.VISIBLE) {
            waveformView.stopAnimation()
            waveformView.visibility = View.GONE
            micIcon.visibility = View.VISIBLE
            iconShowsWaitingAppearance = !when (focusLink.state) {
                FocusLinkStateMachine.State.WAITING,
                FocusLinkStateMachine.State.NO_FOCUS -> true
                else -> false
            }
        }
        val waiting = when (focusLink.state) {
            FocusLinkStateMachine.State.WAITING -> true
            FocusLinkStateMachine.State.NO_FOCUS -> true
            FocusLinkStateMachine.State.PREPARING,
            FocusLinkStateMachine.State.ACTIVE -> false
        }
        if (waiting == iconShowsWaitingAppearance) return
        iconShowsWaitingAppearance = waiting
        if (waiting) {
            buttonContainer.setBackgroundResource(R.drawable.floating_waiting_bg)
            micIcon.setColorFilter(WAITING_GLYPH_COLOR)
            floatingView.alpha = WAITING_ICON_ALPHA
        } else {
            buttonContainer.setBackgroundResource(R.drawable.floating_button_bg)
            micIcon.clearColorFilter()
            floatingView.alpha = ACTIVE_ICON_ALPHA
        }
    }

    /** 전사 큐의 동작 상태를 아이콘 외형에 반영한다 (메인 스레드에서 실행). */
    private fun refreshTranscribeBusy() {
        val busy = synchronized(transcribeQueue) {
            transcribeWorkerRunning || transcribeQueue.isNotEmpty()
        }
        idleHandler.post {
            if (transcribeBusy == busy) return@post
            transcribeBusy = busy
            applyIconAppearance()
        }
    }

    /**
     * 아이콘을 입력 박스 기준 상대 앵커 자리에 띄운다 (v0.8.13).
     * 앵커 기준 bounds를 얻지 못했으면 분리 대기 자리로 폴백한다.
     */
    private fun showFocusIcon() {
        if (!overlayAttached) return
        if (iconSuppressed) {
            floatingView.visibility = View.GONE
            return
        }
        if (!anchorIconSmart()) {
            Log.i(TAG, "앵커 없음 — 분리 대기 자리로 표시")
            anchorIconDetached()
        }
        floatingView.visibility = View.VISIBLE
        refreshOverlayLayout()
        scheduleAnchorCorrection()
    }

    /**
     * 앵커가 계산한 위치를 화면 범위로 clamp해 그대로 적용한다.
     * 단, 같은 상태(필드·키보드·앵커 목표)에서 이미 실측 보정이
     * 확정해 둔 y가 있으면 계산값으로 되돌리지 않고 보정 위치를
     * 유지한다 (v0.8.17 진동 차단 — 재평가가 보정을 되돌리고
     * 재보정이 다시 움직이는 왕복을 끊는다).
     */
    private fun applyAnchorPosition(pureX: Int, pureY: Int, viewWidth: Int, viewHeight: Int) {
        val params = layoutParams ?: return
        params.x = clampButtonX(pureX, viewWidth)
        var clampedY = clampButtonY(pureY, viewHeight)
        val correctedY = lastCorrectedY
        if (correctedY != null && lastCorrectedSignature != null) {
            val prospectiveTarget =
                AnchorMath.buttonBottomForWindowY(clampedY, currentButtonBottomInset())
            if (correctionSignature(prospectiveTarget) == lastCorrectedSignature) {
                clampedY = correctedY
            }
        }
        params.y = clampedY
    }

    /**
     * 설정된 쪽 화면 엣지에서 일정 간격 안쪽의 x 좌표 (v0.8.13).
     * 기본은 오른쪽 엣지, 사용자가 설정에서 왼쪽을 고르면 왼쪽 엣지.
     */
    private fun edgeAnchoredX(viewWidth: Int): Int {
        val metrics = resources.displayMetrics
        val margin = (EDGE_MARGIN_DP * metrics.density).toInt()
        val alignRight = settingsStore.iconSide != SettingsStore.ICON_SIDE_LEFT
        val anchor = focusedAnchorBounds ?: focusedFieldBounds
        val win = focusedWindowBounds
        val isBar = focusedAnchorBounds != null && focusedAnchorIsBar
        val winW = win?.width() ?: screenWidthPx()
        val winH = win?.height() ?: 0
        val fullH = metrics.heightPixels
        val xRes = AnchorMath.anchorXResult(
            alignRight = alignRight,
            anchorLeft = anchor?.left,
            anchorRight = anchor?.right,
            windowLeft = win?.left,
            windowRight = win?.right,
            screenWidth = screenWidthPx(),
            viewWidth = viewWidth,
            marginPx = margin,
            isBarContainer = isBar,
            windowHeight = winH,
            fullScreenHeight = fullH,
            useUnfoldedFullWidthRatio = true
        )
        val formMode = if (AnchorMath.isNarrowForm(winW, winH, fullH)) "folded" else "unfolded"
        val barL = anchor?.left ?: -1
        val barR = anchor?.right ?: -1
        val winR = win?.right ?: -1
        val msg = "anchorX pkg=${focusedFieldPackage ?: "-"} form=$formMode winW=$winW windowRight=$winR " +
            "imeVisible=${lastObservedKeyboardTop != null} trigger=$lastReevalTriggerSource " +
            "alignRight=$alignRight isBar=$isBar fallback=${xRes.fallbackUsed} " +
            "barLeft=$barL barRight=$barR chosenBarBounds=$anchor winBounds=$win " +
            "screenW=${screenWidthPx()} viewW=$viewWidth margin=$margin chosenAnchorX=${xRes.x}"
        Log.i("MalgeulAnchor", msg)
        diagFormMode = formMode
        diagIsBar = isBar
        diagFallbackUsed = xRes.fallbackUsed
        appendAnchorTrace(
            "pkg=${focusedFieldPackage ?: "-"} form=$formMode winW=$winW windowRight=$winR " +
                "barLeft=$barL barRight=$barR isBar=$isBar fallback=${xRes.fallbackUsed} " +
                "chosenAnchorX=${xRes.x} trig=$lastReevalTriggerSource " +
                "ime=${lastObservedKeyboardTop ?: "off"}"
        )
        return xRes.x
    }

    /**
     * 아이콘 위치의 앵커 (v0.8.13, 후보 선택은 v0.8.15에서 재작성).
     *
     * 앵커 계산 (화면 좌표, 오버레이 창 기준):
     * - 가로: 화면 엣지 기준 — 설정된 쪽(기본 오른쪽, 설정에서 왼쪽)
     *   엣지에서 [EDGE_MARGIN_DP]만큼 안쪽. 입력 상자의 가로 위치에는
     *   의존하지 않는다.
     * - 세로: 버튼 아래쪽 끝(= 오버레이 아래쪽 끝)이 입력 박스 상단
     *   경계에서 [AnchorMath.GAP_PX]만큼 위에 있게 한다. 버튼이
     *   입력창을 전혀 가리지 않는다. 오버레이는 [라벨+버튼] 구조라
     *   창의 y는 버튼 아래쪽 끝에서 전체 높이를 뺀 값이다 — 라벨이
     *   붙어도 버튼 자리는 그대로다. 위에 공간이 없으면 입력 박스
     *   아래에 붙이는 규칙(v0.8.14)까지, 순수 판정은 [AnchorMath]가
     *   맡는다. v0.8.16에서는 여기서 적용한 y를 1차 근사로 보고 적용
     *   뒤 실측 보정([scheduleAnchorCorrection])이 최종 위치를
     *   확정했지만, v0.8.17에서 오차의 구조적 원인(창 좌표 원점과
     *   bounds 좌표계의 불일치)을 LayoutParams 플래그로 정렬한
     *   뒤로는 계산한 y가 그대로 확정값이다 — 실측 보정은 분할화면·
     *   팝업 같은 예외 모드에서만 도는 안전망으로 축소됐다.
     *
     * 후보는 입력 바 영역 → 필드 영역 순으로 시도한다. v0.8.14까지는
     * 바 영역 하나만 검사해, 그것이 과대하다는 이유로 필드 영역이
     * 정상인데도 폴백으로 떨어지는 일이 있었다. v0.8.15에서는 ① 정상
     * bounds를 가진 후보를 먼저 찾고 ② 전부 과대하면 bottom 기준
     * 추정([AnchorMath.Mode.ABOVE_ESTIMATE])으로라도 앵커를 건다.
     * 그래도 걸 수 없을 때만(둘 다 없거나 빈 영역) false —
     * 호출부가 분리 대기 폴백으로 물러난다. 모든 판정은 앵커 진단
     * ([recordAnchorDiagnostics])에 남는다.
     *
     * 위치는 절대 좌표로 저장하지 않고, 포커스·창 변화 때마다 이
     * 상대 계산으로 다시 정한다 — 폴더블 접힘/펼침, 앱마다 다른 입력
     * 박스 위치, 키보드·첨부 패널 높이 차이가 전부 입력 박스 위치
     * 하나로 흡수되는 것이 이 사양의 설계 의도다. 필드가 움직이면
     * refreshFocusedField의 같은-필드 재통보 경로가 이 함수를 다시
     * 불러 따라가게 한다.
     */
    private fun anchorIconSmart(): Boolean {
        if (layoutParams == null) return false
        val (viewWidth, viewHeight) = measureOverlaySize()
        // 진단용 측정값 (v0.8.16): 창 측정 크기와, 레이아웃이 잡힌
        // 뒤에 읽을 수 있는 창 안 버튼 위치(오프셋+높이)를 남긴다.
        diagViewWidth = viewWidth
        diagViewHeight = viewHeight
        diagButtonHeight = if (::buttonContainer.isInitialized) {
            buttonContainer.height.takeIf { it > 0 }
                ?: buttonContainer.measuredHeight
        } else {
            0
        }
        diagButtonInset = laidOutButtonBottomInset() ?: viewHeight
        val metrics = resources.displayMetrics
        // 화면 높이는 bounds와 같은 전체 화면 좌표계 기준으로 잡는다
        // (v0.8.17 — [currentScreenBounds]).
        val screenHeight = screenHeightPx()
        val keyboardTop = currentKeyboardTop()
        val candidates = ArrayList<Pair<String, Rect>>(2)
        focusedAnchorBounds?.let {
            candidates.add((if (focusedAnchorIsBar) "bar" else "field") to it)
        }
        focusedFieldBounds?.let { candidates.add("field" to it) }
        // 1차: 정상 bounds를 가진 후보로 정확히 앵커한다.
        for ((source, b) in candidates) {
            if (AnchorMath.classify(b.width(), b.height(), screenHeight) !=
                AnchorMath.BoundsKind.NORMAL
            ) {
                continue
            }
            val d = AnchorMath.anchorDecision(
                b.top, b.bottom, b.width(), b.height(),
                viewHeight, screenHeight, metrics.density, keyboardTop
            ) ?: continue
            applyAnchorPosition(edgeAnchoredX(viewWidth), d.y, viewWidth, viewHeight)
            noteAnchorTarget()
            recordAnchorDiagnostics(source, b, "accepted", d, null)
            Log.i(TAG, "앵커($source): bounds=$b -> x=${layoutParams?.x} y=${layoutParams?.y}")
            return true
        }
        // 2차: 전부 과대 bounds — 통째로 버리지 않고 bottom 기준으로
        // 입력 바 상단을 추정해 그 위에 확실히 띄운다 (v0.8.15).
        // v0.8.14의 가드가 과대 영역을 기각해 폴백(입력 바와 겹치는
        // 자리)으로 떨어진 것이 Muse 앱 결함의 구조였다.
        for ((source, b) in candidates) {
            if (AnchorMath.classify(b.width(), b.height(), screenHeight) !=
                AnchorMath.BoundsKind.OVERSIZED
            ) {
                continue
            }
            val d = AnchorMath.anchorDecision(
                b.top, b.bottom, b.width(), b.height(),
                viewHeight, screenHeight, metrics.density, keyboardTop,
                // 실측 상단 우선 (v0.8.17): 바가 실제 컨테이너로 잡힌
                // 경우, 고정 높이 추정이 실측 필드 상단보다 아래로
                // 내려가지 않게 필드 상단을 함께 넘긴다.
                fieldTop = if (focusedAnchorIsBar) focusedFieldBounds?.top else null
            ) ?: continue
            applyAnchorPosition(edgeAnchoredX(viewWidth), d.y, viewWidth, viewHeight)
            noteAnchorTarget()
            recordAnchorDiagnostics(source, b, "oversized -> bottom estimate", d, null)
            Log.i(
                TAG,
                "앵커 추정($source): bounds=$b barTop=${d.estimatedBarTop} " +
                    "-> x=${layoutParams?.x} y=${layoutParams?.y}"
            )
            return true
        }
        // 앵커를 걸 수 없다 — 사유를 메모해 두고, 이어지는 폴백의
        // 진단 문구에 붙인다.
        lastAnchorAttemptNote = if (candidates.isEmpty()) {
            "no bounds"
        } else {
            candidates.joinToString(", ") { (source, b) ->
                "$source=${describeBoundsKind(b, screenHeight)} $b"
            }
        }
        return false
    }

    /** bounds 분류를 진단 문구용 짧은 표기로 바꾼다 (v0.8.15). */
    private fun describeBoundsKind(b: Rect, screenHeight: Int): String =
        when (AnchorMath.classify(b.width(), b.height(), screenHeight)) {
            AnchorMath.BoundsKind.EMPTY -> "empty"
            AnchorMath.BoundsKind.NORMAL -> "normal"
            AnchorMath.BoundsKind.OVERSIZED ->
                "oversized(h=${b.height()}>${screenHeight / 2})"
        }

    /**
     * 분리 대기 자리 (v0.8.13, 바 회피로 v0.8.15에서 재작성). **필드에
     * 포커스가 있는데** 앵커 bounds를 얻지 못했을 때만 쓰는 폴백이다 —
     * 포커스 자체가 없는 경우는 이 자리에 띄우지 않고 숨긴다
     * ([hideIcon]). 가로는 엣지 기준([edgeAnchoredX])으로 포커스
     * 앵커와 같다. 세로는 기준 하단(키보드 상단 → 포커스 창의 하단 →
     * 화면 하단)에서 입력 바 추정 띠를 건너뛴 자리다
     * ([AnchorMath.fallbackY]) — v0.8.14까지의 폴백은 키보드 상단·
     * 화면 최하단에 바짝 붙어, 채팅 앱에서는 그 자리가 곧 입력 바
     * (전송·마이크 버튼) 위였다. 폴백에서조차 앱 버튼을 덮지 않는
     * 것이 v0.8.15의 교정이다. 이 자리도 절대 좌표 저장이 아니라
     * 매번 상대 계산으로 정한다.
     */
    private fun anchorIconDetached() {
        val params = layoutParams ?: return
        val (viewWidth, viewHeight) = measureOverlaySize()
        diagViewWidth = viewWidth
        diagViewHeight = viewHeight
        diagButtonHeight = if (::buttonContainer.isInitialized) {
            buttonContainer.height.takeIf { it > 0 }
                ?: buttonContainer.measuredHeight
        } else {
            0
        }
        diagButtonInset = laidOutButtonBottomInset() ?: viewHeight
        val metrics = resources.displayMetrics
        val keyboardTop = currentKeyboardTop()
        val windowBottom = focusedWindowBounds?.bottom
        val pureY = AnchorMath.fallbackY(
            keyboardTop, windowBottom, screenHeightPx(), viewHeight, metrics.density
        )
        applyAnchorPosition(edgeAnchoredX(viewWidth), pureY, viewWidth, viewHeight)
        noteAnchorTarget()
        val ref = when {
            keyboardTop != null -> "keyboardTop=$keyboardTop"
            windowBottom != null -> "windowBottom=$windowBottom"
            else -> "screenBottom"
        }
        recordAnchorDiagnostics(
            "fallback", null, "anchor unavailable ($lastAnchorAttemptNote)", null, ref
        )
        Log.i(TAG, "앵커(분리 대기): ref=$ref -> x=${params.x} y=${params.y}")
    }

    /**
     * 마지막 앵커 판정을 설정 저장소에 남긴다 (v0.8.15 진단 계측).
     * 설정 화면의 '앵커 진단' 항목이 이 문구를 그대로 표시한다 —
     * 실기기에서 위치가 어긋났을 때, 재원씨가 설정 화면 스크린샷 한
     * 장만 보내면 얻은 bounds(소스 노드·클래스명), 가드 채택/기각과
     * 사유, 최종 배치 모드, 최종 좌표를 한 번에 읽을 수 있게 하는
     * 것이 목적이다. 숨김(포커스 없음·우리 앱/런처 억제)은 배치
     * 판정이 아니므로 기록하지 않는다 — 설정 화면을 여는 순간 방금
     * 전의 판정이 억제 기록으로 덮이면 계측이 무의미해지기 때문이다.
     * 같은 문구는 다시 쓰지 않아, 재평가가 잦아도 저장소 쓰기는
     * 판정이 바뀔 때만 일어난다. 평소 표시 동작에는 영향이 없다.
     */
    private fun recordAnchorDiagnostics(
        source: String,
        bounds: Rect?,
        verdict: String,
        decision: AnchorMath.Decision?,
        fallbackRef: String?
    ) {
        diagSource = source
        diagBounds = bounds?.let { Rect(it) }
        diagVerdict = verdict
        diagDecision = decision
        diagFallbackRef = fallbackRef
        // 새 판정이 기록되면 이전 판정의 실측 줄은 무효 — 보정 패스가
        // 이번 판정의 값으로 다시 채운다.
        diagPostLayout = null
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val fieldText = buildString {
            append(focusedFieldClassName ?: "-")
            focusedFieldBounds?.let { append(' ').append(it.toShortString()) }
        }
        val barText = buildString {
            append(focusedAnchorClassName ?: "-")
            focusedAnchorBounds?.let { append(' ').append(it.toShortString()) }
        }
        val sourceText = buildString {
            append(diagSource)
            diagBounds?.let { append(' ').append(it.toShortString()) }
        }
        val modeText = when {
            diagDecision != null -> when (diagDecision!!.mode) {
                AnchorMath.Mode.ABOVE -> "above"
                AnchorMath.Mode.BELOW -> "below"
                AnchorMath.Mode.ABOVE_ESTIMATE ->
                    "above-estimate(barTop=${diagDecision!!.estimatedBarTop})"
            }
            diagFallbackRef != null -> "fallback(ref=$diagFallbackRef)"
            else -> "-"
        }
        val viewText = if (diagViewHeight > 0) {
            buildString {
                append(diagViewWidth).append('x').append(diagViewHeight)
                    .append(" btnInset=").append(diagButtonInset)
                    .append(" btnH=").append(diagButtonHeight)
                anchorTargetButtonBottom?.let { append(" targetBtnBottom=").append(it) }
            }
        } else null
        anchorDiagnosticsLog.recordDecision(
            AnchorDiagnosticsLog.DecisionEntry(
                timestamp = time,
                packageName = focusedFieldPackage ?: "-",
                form = diagFormMode,
                fieldText = fieldText,
                barText = barText,
                sourceText = sourceText,
                verdict = diagVerdict,
                modeText = modeText,
                computedX = layoutParams?.x,
                computedY = layoutParams?.y,
                isBar = diagIsBar,
                fallback = diagFallbackUsed,
                viewText = viewText,
                postText = null,
                parents = diagParents
            )
        )
        renderAnchorDiagnostics()
    }

    /**
     * 앵커 진단 문구를 현재 누적 로그에서 조립해 저장소에 쓴다 (v0.9.12, 보드 137행).
     * 최근 50건의 판정 상세(패키지명·폼·계산 위치·실제 렌더링 위치)와
     * 최근 50줄의 trace(실측 post 병기)를 25,000자 상한 내에서 보관한다.
     */
    private fun appendAnchorTrace(entry: String) {
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        anchorDiagnosticsLog.appendTrace(stamp, entry)
    }

    private fun renderAnchorDiagnostics() {
        if (!::settingsStore.isInitialized) return
        val text = anchorDiagnosticsLog.render(AnchorDiagnosticsLog.MAX_TOTAL_CHARS)
        if (settingsStore.anchorDiagnostics != text) {
            settingsStore.anchorDiagnostics = text
        }
    }

    /**
     * 창 안 버튼 아래쪽 끝의 인셋(창 상단 기준 거리)을 레이아웃된
     * 뷰에서 읽는다 (v0.8.16). 버튼 컨테이너의 top+height — 라벨이
     * 붙으면 그만큼 커진다. 아직 레이아웃 전이라 읽을 수 없으면
     * null이고, 호출부는 창 측정 높이로 대신한다(이 레이아웃에서는
     * 버튼이 마지막 자식이라 둘은 같다).
     */
    private fun laidOutButtonBottomInset(): Int? {
        if (!::buttonContainer.isInitialized) return null
        val top = buttonContainer.top
        val height = buttonContainer.height
        return if (height > 0 && top >= 0) top + height else null
    }

    /**
     * 방금 적용한 앵커의 버튼 하단 목표를 확정한다 (v0.8.16).
     * 목표는 clamp까지 반영된 최종 params.y + 버튼 인셋 — 우리가
     * 창 시스템에 실제로 요구한 버튼 아래쪽 끝이다. 보정 카운터도
     * 여기서 새로 시작한다. 단 보정 재진입 차단은 카운터가 아니라
     * 상태 서명([lastCorrectedSignature])이 맡는다 — 재앵커가
     * 카운터를 리셋해도 같은 상태에서는 재보정이 걸리지 않는다
     * (v0.8.17).
     */
    private fun noteAnchorTarget() {
        val params = layoutParams ?: return
        anchorTargetButtonBottom =
            AnchorMath.buttonBottomForWindowY(params.y, currentButtonBottomInset())
        anchorCorrectionCount = 0
    }

    /** 버튼 하단 인셋의 현재 최선 추정 — 실측 레이아웃 → 진단 측정 → 창 높이 순 (v0.8.17에서 공용화). */
    private fun currentButtonBottomInset(): Int =
        laidOutButtonBottomInset()
            ?: diagButtonInset.takeIf { it > 0 }
            ?: measureOverlaySize().second

    /**
     * 보정 상태 서명 (v0.8.17). 필드 키·키보드 상단·앵커 목표(버튼
     * 하단)가 모두 같으면 같은 상태로 본다. 목표가 없으면 null —
     * 그 경우 재진입 차단은 걸지 않는다.
     */
    private fun correctionSignature(targetBottom: Int?): String? {
        val target = targetBottom ?: return null
        val wb = focusedWindowBounds
        val screen = currentScreenBounds()
        return "${focusLink.focusedFieldKey}|${currentKeyboardTop()}|$target|" +
            "${wb?.width() ?: 0}x${wb?.height() ?: 0}|${screen.width()}x${screen.height()}"
    }

    /**
     * 포커스 창이 화면 전체를 채우지 않는 예외 모드인지 (v0.8.17).
     * 분할화면·팝업(자유형) 창에서는 창 원점과 화면 좌표계의 관계가
     * 전체화면과 달라질 수 있어, 실측 보정 안전망이 도는 조건으로
     * 쓴다. 포커스 창 bounds를 아직 모르면 예외로 보지 않는다 —
     * 안전망은 확인된 예외에서만 동작한다.
     */
    private fun isExceptionalWindowMode(): Boolean {
        val wb = focusedWindowBounds ?: return false
        val screen = currentScreenBounds()
        return wb.width() < screen.width() || wb.height() < screen.height()
    }

    /**
     * 적용 후 실측 보정 (v0.8.16 도입, v0.8.17에서 안전망으로 축소).
     * 레이아웃이 끝난 뒤 버튼의 실제 아래쪽 끝을
     * getLocationOnScreen으로 읽어 목표와 비교하고 진단에 남긴다.
     * 실제 보정(params.y 수정)은 v0.8.17부터 분할화면·팝업 같은
     * 예외 모드([isExceptionalWindowMode])에서 오차가 허용 범위
     * ([ANCHOR_CORRECTION_TOLERANCE_PX])를 넘을 때만 최대
     * [MAX_ANCHOR_CORRECTIONS]회 적용한다.
     *
     * 배경: v0.8.15 실측 세 건(뮤즈·카톡·메시지)에서 앵커 판정은
     * 전부 accepted·above로 정상이었고 계산된 y도 의도대로였지만,
     * 실제 링 중심이 bar.top에 걸렸다 — 적용한 y와 실제 버튼 위치
     * 사이의 오차가 앱마다 달라(고정 상수 보정 불가) 코드 안에서는
     * 원인을 확정할 수 없었다. v0.8.16은 그 오차를 렌더링 결과를
     * 되읽는 폐루프로 닫았지만, 설화씨 소스 검토(v0.8.12 기준)로
     * 오차의 구조적 원인 — getBoundsInScreen 좌표계와 창 LayoutParams
     * 원점의 불일치 — 이 확정돼 v0.8.17에서 원점을 정렬했다.
     * 좌표계가 맞은 뒤의 상시 보정은 깜빡임·진동의 위험만 남으므로,
     * 보정은 예외 모드의 안전망으로 좁히고 실측 기록('post:' 줄)은
     * 그대로 남겨 다음 검증에서 숫자로 확인할 수 있게 한다.
     * 여기에 상태 서명 가드까지 겹친다: 보정을 한 번 적용한
     * 상태(필드·키보드·앵커 목표)에서는 재보정을 차단하고
     * ([lastCorrectedSignature]), 재앵커도 보정 위치를 유지하며
     * ([applyAnchorPosition]), 같은 좌표의 레이아웃 재적용은
     * 건너뛴다 ([refreshOverlayLayout]) — v0.8.16 실기기에서
     * 키보드가 열린 채 버튼이 계속 미끄러지듯 흔들린 지속 진동이
     * 이 세 겹으로 끊긴다.
     */
    private fun scheduleAnchorCorrection() {
        val target = anchorTargetButtonBottom ?: return
        if (!overlayAttached || !::floatingView.isInitialized) return
        floatingView.post {
            if (anchorTargetButtonBottom != target) return@post
            if (draggingNow || floatingView.visibility != View.VISIBLE) return@post
            val params = layoutParams ?: return@post
            val winLoc = IntArray(2)
            floatingView.getLocationOnScreen(winLoc)
            val btnLoc = IntArray(2)
            buttonContainer.getLocationOnScreen(btnLoc)
            val btnHeight = buttonContainer.height.takeIf { it > 0 }
                ?: buttonContainer.measuredHeight
            if (btnHeight <= 0) return@post
            val actualBottom = btnLoc[1] + btnHeight
            val delta = AnchorMath.correctionDelta(target, actualBottom)
            val btnOffsetInWindow = btnLoc[1] - winLoc[1]
            val postFull =
                "win=(${winLoc[0]},${winLoc[1]}) btn=(${btnLoc[0]},${btnLoc[1]})" +
                    " btnBottom=$actualBottom btnOffsetY=$btnOffsetInWindow" +
                    " delta=$delta tries=$anchorCorrectionCount"
            diagPostLayout = postFull
            anchorDiagnosticsLog.updateLatestDecisionPost(postFull)
            anchorDiagnosticsLog.attachPostToLatestTrace(
                "post=(${btnLoc[0]},${btnLoc[1]}) btnBottom=$actualBottom"
            )
            renderAnchorDiagnostics()
            Log.i(
                TAG,
                "앵커 실측: winY=${winLoc[1]} btnBottom=$actualBottom " +
                    "target=$target delta=$delta"
            )
            val signature = correctionSignature(target)
            if (Math.abs(delta) > ANCHOR_CORRECTION_TOLERANCE_PX &&
                anchorCorrectionCount < MAX_ANCHOR_CORRECTIONS &&
                isExceptionalWindowMode() &&
                signature != lastCorrectedSignature
            ) {
                anchorCorrectionCount++
                val (_, vh) = measureOverlaySize()
                params.y = clampButtonY(params.y + delta, vh)
                // 이 상태에서는 다시 보정하지 않는다 — 재앵커가
                // 카운터를 리셋해도 서명이 남아 왕복을 막는다.
                lastCorrectedSignature = signature
                lastCorrectedY = params.y
                refreshOverlayLayout()
                // 보정한 자리를 다시 실측해 진단에 최종값을 남긴다.
                // 재측정 패스는 서명 가드에 걸려 위치를 다시 쓰지
                // 않는다.
                scheduleAnchorCorrection()
            } else if (Math.abs(delta) > ANCHOR_CORRECTION_TOLERANCE_PX &&
                signature != null && signature == lastCorrectedSignature
            ) {
                Log.i(TAG, "앵커 실측 보정 재진입 차단 (같은 상태): delta=$delta")
            }
        }
    }

    /**
     * 현재 맥락에 맞는 자리로 아이콘을 다시 맞춘다 (v0.8.13, 숨김
     * 판정은 v0.8.14). 포커스 상태면 입력 박스 앵커, 포커스가 없으면
     * 숨김. 설정의 아이콘 좌우 변경·드래그 종료처럼 위치만 다시
     * 정하면 되는 지점에서 쓴다.
     */
    private fun reanchorIcon() {
        if (!overlayAttached || !::floatingView.isInitialized) return
        if (focusLink.state == FocusLinkStateMachine.State.NO_FOCUS) {
            hideIcon()
        } else {
            showFocusIcon()
        }
    }

    /** [computeBarBounds]의 결과 — 영역과 함께, 어떤 노드의 영역인지(앵커 진단용)를 돌려준다 (v0.8.15). */
    private data class BarBoundsResult(
        val bounds: Rect,
        val nodeClassName: String?,
        val isBarContainer: Boolean
    )

    /**
     * 입력 바 영역을 구한다 (v0.2.34). 필드의 부모를 최대 4단계까지
     * 올라가며, 필드 오른쪽 끝보다 40dp 이상 더 오른쪽으로 뻗어
     * (마이크 아이콘 같은 바 오른쪽 요소를 포함) 높이가 필드의 2배를
     * 넘지 않는 가장 안쪽 컨테이너를 바 영역으로 삼는다. 없으면 필드
     * 영역 자체를 돌려준다. v0.8.15부터는 선택된 노드의 클래스명과
     * 실제 바 컨테이너를 찾았는지도 함께 돌려줘, 앵커 진단이 소스를
     * 구분할 수 있게 한다.
     */
    private fun computeBarBounds(
        field: AccessibilityNodeInfo,
        fieldBounds: Rect,
        windowBounds: Rect? = null
    ): BarBoundsResult {
        val density = resources.displayMetrics.density
        val minRightExtend = (40 * density).toInt()
        val isGeminiHost = AnchorMath.isGeminiPackage(focusedFieldPackage)
        // v0.9.11 (보드 82행 Fold6 SM-F956W 실기기 trace 반영):
        // googlequicksearchbox/bard 호스트에서는 Compose/Fragment 계층이 깊고 패딩·반올림
        // 오차가 생길 수 있어 depth 8→12, 높이 상한 max(fieldH*3, 128dp), 수직 허용 오차 6dp로
        // 확장한다. 타 앱은 기존 높이 상한(max(fieldH*2, 96dp))을 유지한다.
        val maxBarHeight = if (isGeminiHost) {
            maxOf(fieldBounds.height() * 3, (128 * density).toInt())
        } else {
            maxOf(fieldBounds.height() * 2, (96 * density).toInt())
        }
        val verticalTol = if (isGeminiHost) (6 * density).toInt() else 0
        val maxDepth = if (isGeminiHost) 12 else 8
        val maxDualSideExpand = (100 * density).toInt()
        val ancestorTrace = StringBuilder()
        val parentSnapshots = ArrayList<String>(5)
        var result: Rect? = null
        var resultClassName: String? = null
        var node: AccessibilityNodeInfo? = field.parent
        var depth = 0
        while (node != null && depth < maxDepth) {
            val b = Rect()
            node.getBoundsInScreen(b)
            val clsShort = node.className?.toString()?.substringAfterLast('.') ?: "?"
            if (parentSnapshots.size < 5) {
                parentSnapshots.add("d$depth $clsShort ${b.toShortString()} cc=${node.childCount}")
            }
            val enclosesField = AnchorMath.enclosesFieldForBar(
                fieldLeft = fieldBounds.left,
                fieldTop = fieldBounds.top,
                fieldRight = fieldBounds.right,
                fieldBottom = fieldBounds.bottom,
                candLeft = b.left,
                candTop = b.top,
                candRight = b.right,
                candBottom = b.bottom,
                minRightExtendPx = minRightExtend,
                maxBarHeightPx = maxBarHeight,
                verticalTolerancePx = verticalTol
            )
            val prev = result
            val skipOuter = enclosesField && prev != null && AnchorMath.isOuterCenteringWrapper(
                prevLeft = prev.left,
                prevRight = prev.right,
                candidateLeft = b.left,
                candidateRight = b.right,
                candidateChildCount = node.childCount,
                windowLeft = windowBounds?.left,
                windowRight = windowBounds?.right,
                maxDualSideExpandPx = maxDualSideExpand
            )
            val picked = enclosesField && !skipOuter && (prev == null || b.width() > prev.width())
            if (picked) {
                result = b
                resultClassName = node.className?.toString()
            }
            if (ancestorTrace.isNotEmpty()) ancestorTrace.append(" | ")
            ancestorTrace.append(
                "d$depth($clsShort cc=${node.childCount} b=$b enc=$enclosesField skip=$skipOuter pick=$picked)"
            )
            val next = node.parent
            node.recycle()
            node = next
            depth++
        }
        while (node != null) {
            val next = node.parent
            node.recycle()
            node = next
        }
        diagParents = parentSnapshots
        // v0.9.13 (보드 82행 Fold8 펼침 실측):
        // 조상 탐색이 d0 ScrollView → d1 FrameLayout 전체 화면으로 점프해 캡슐을 못 잡은 경우,
        // Gemini 호스트에 한해 EditText와 같은 수직 띠의 형제/인접 버튼 노드(마이크·Live 등)까지
        // 확장 탐색해 실제 캡슐의 우측 끝을 구한다.
        val expandedGeminiBand = if (result == null && isGeminiHost) {
            expandGeminiCapsuleByVerticalBand(
                field = field,
                fieldBounds = fieldBounds,
                windowBounds = windowBounds,
                density = density,
                minRightExtendPx = minRightExtend,
                maxBandHeightPx = maxBarHeight
            )
        } else null
        val finalResult = when {
            result != null -> BarBoundsResult(result, resultClassName, true)
            expandedGeminiBand != null -> BarBoundsResult(expandedGeminiBand, "gemini-band-expanded", true)
            else -> BarBoundsResult(Rect(fieldBounds), field.className?.toString(), false)
        }
        Log.i(
            "MalgeulAnchor",
            "barBounds pkg=${focusedFieldPackage ?: "-"} gemini=$isGeminiHost " +
                "imeVisible=${lastObservedKeyboardTop != null} trigger=$lastReevalTriggerSource " +
                "field=$fieldBounds win=$windowBounds chosenBarBounds=${finalResult.bounds} " +
                "isBar=${finalResult.isBarContainer} chain=[$ancestorTrace]"
        )
        return finalResult
    }

    /**
     * Gemini 호스트에서 조상 탐색이 캡슐 컨테이너를 못 잡았을 때, 최대 4단계 상위까지
     * 올라가며 EditText와 같은 수직 띠에 위치한 형제/인접 버튼 노드(마이크·Live 등)의
     * 경계를 수집해 우측 끝을 확장한다 (v0.9.13, 보드 82행 Fold8 펼침 실측).
     */
    private fun expandGeminiCapsuleByVerticalBand(
        field: AccessibilityNodeInfo,
        fieldBounds: Rect,
        windowBounds: Rect?,
        density: Float,
        minRightExtendPx: Int,
        maxBandHeightPx: Int
    ): Rect? {
        val winW = windowBounds?.width() ?: screenWidthPx()
        val maxCandWidth = (winW * 0.90f).toInt().coerceAtLeast(fieldBounds.width())
        val maxGapPx = (160 * density).toInt()
        val bandVertTolPx = (16 * density).toInt()
        val candidates = ArrayList<AnchorMath.RectBox>()
        val maxNodes = 120
        var visited = 0

        fun collectSubtree(rootNode: AccessibilityNodeInfo, depth: Int) {
            if (visited >= maxNodes || depth > 5) return
            val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            queue.addLast(rootNode to depth)
            while (queue.isNotEmpty() && visited < maxNodes) {
                val (cur, d) = queue.removeFirst()
                visited++
                val r = Rect()
                cur.getBoundsInScreen(r)
                if (r.width() in 1..maxCandWidth &&
                    r.right > fieldBounds.right &&
                    AnchorMath.isInSameVerticalBand(
                        fieldTop = fieldBounds.top,
                        fieldBottom = fieldBounds.bottom,
                        candTop = r.top,
                        candBottom = r.bottom,
                        verticalTolerancePx = bandVertTolPx,
                        maxBandHeightPx = maxBandHeightPx
                    )
                ) {
                    candidates.add(AnchorMath.RectBox(r.left, r.top, r.right, r.bottom))
                }
                if (d < 5) {
                    for (i in 0 until cur.childCount) {
                        val child = cur.getChild(i) ?: continue
                        queue.addLast(child to (d + 1))
                    }
                }
                if (cur !== rootNode) {
                    cur.recycle()
                }
            }
            while (queue.isNotEmpty()) {
                val (rem, _) = queue.removeFirst()
                if (rem !== rootNode) rem.recycle()
            }
        }

        var scope: AccessibilityNodeInfo? = field.parent
        var hops = 0
        while (scope != null && hops < 4) {
            collectSubtree(scope, 0)
            val expanded = AnchorMath.expandBandRightEdge(
                fieldLeft = fieldBounds.left,
                fieldTop = fieldBounds.top,
                fieldRight = fieldBounds.right,
                fieldBottom = fieldBounds.bottom,
                candidates = candidates,
                maxHorizontalGapPx = maxGapPx,
                verticalTolerancePx = bandVertTolPx,
                maxBandHeightPx = maxBandHeightPx,
                maxCandidateWidthPx = maxCandWidth
            )
            if (expanded.right >= fieldBounds.right + minRightExtendPx) {
                scope.recycle()
                return Rect(expanded.left, expanded.top, expanded.right, expanded.bottom)
            }
            val next = scope.parent
            scope.recycle()
            scope = next
            hops++
        }
        scope?.recycle()
        return null
    }

    /**
     * 포커스가 입력 필드를 떠났을 때의 표시 (v0.8.14 — v0.8.13의 분리
     * 대기 표시를 되돌린 교정). 포커스된 편집 필드가 없으면 아이콘을
     * 숨긴다. 상태 기계의 HideIcon은 NO_FOCUS 전이에서만 나오므로
     * 이 경로는 "필드 포커스 자체가 없는 경우" 전용이다 — 필드는
     * 있는데 bounds만 얻지 못한 경우는 [showFocusIcon]의 분리 대기
     * 폴백이 맡는다. 키보드가 내려간 것만으로는 이 경로에 오지
     * 않는다: 포커스가 필드에 남아 있으면 상태가 WAITING·PREPARING
     * 으로 유지돼 아이콘이 앵커 자리에 그대로 남는다.
     */
    private fun hideIcon() {
        if (!overlayAttached) return
        // 숨은 아이콘에는 실측 보정을 걸지 않는다 (v0.8.16).
        anchorTargetButtonBottom = null
        // 보정 서명도 비운다 — 다시 뜰 때는 새 상태로 시작한다 (v0.8.17).
        lastCorrectedSignature = null
        lastCorrectedY = null
        floatingView.visibility = View.GONE
    }

    /**
     * 포커스가 편집 필드를 떠났음을 상태 기계에 알린다 (v0.2.27).
     * findFocus 재평가를 거치지 않는 직접 통지 경로 — 같은 창 안에서
     * 포커스만 옮겨 가면 창 이벤트가 오지 않고 findFocus가 낡은 필드를
     * 계속 돌려주는 기종(폴드6 실측)이 있어, 이벤트가 이탈을 직접
     * 알려 주는 경우에는 이쪽을 쓴다.
     */
    private fun notifyFocusLost() {
        focusedFieldBounds = null
        focusedAnchorBounds = null
        focusedWindowBounds = null
        focusedFieldClassName = null
        focusedAnchorClassName = null
        focusedAnchorIsBar = false
        focusedFieldPackage = null
        // 보정 서명도 비운다 — 다음 포커스는 새 상태다 (v0.8.17).
        lastCorrectedSignature = null
        lastCorrectedY = null
        applyFocusActions(focusLink.onFocusChanged(null))
    }

    /**
     * 지금 포커스된 편집 가능 필드를 다시 읽어 상태 기계에 알린다
     * (v0.2.26). 우리 앱 자신의 화면은 대상이 아니다 — 설정 화면의
     * 입력칸에서까지 아이콘이 뜨고 녹음이 시작되면 안 된다.
     */
    private fun refreshFocusedField(triggerSource: String = "manual", forceFresh: Boolean = false) {
        lastReevalTriggerSource = triggerSource
        if (!overlayAttached) return
        val root = rootInActiveWindow ?: return
        try {
            if (forceFresh) {
                try { root.refresh() } catch (_: Exception) {}
                lastCorrectedSignature = null
                lastCorrectedY = null
            }
            val rootPackage = root.packageName?.toString()
            if (rootPackage == packageName || rootPackage in LAUNCHER_PACKAGES) {
                // 우리 앱 화면과 홈 화면(런처)에서는 아이콘을 띄우지
                // 않는다 (v0.2.31). 런처의 검색창(파인더 등)이 편집
                // 가능 노드로 잡히거나 이전 앱의 포커스 상태가 남아
                // 홈 화면에 아이콘이 잔류하던 문제의 차단 지점.
                // v0.8.14에서도 이 억제는 그대로 유지된다
                // ([iconSuppressed]).
                iconSuppressed = true
                notifyFocusLost()
                return
            }
            iconSuppressed = false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (forceFresh && focused != null) {
                try { focused.refresh() } catch (_: Exception) {}
            }
            val editable = focused?.takeIf { it.isEditable }
            if (editable == null) {
                notifyFocusLost()
            } else {
                val windowBounds = Rect()
                root.getBoundsInScreen(windowBounds)
                if (windowBounds.width() > 0 && windowBounds.height() > 0) {
                    focusedWindowBounds = windowBounds
                } else if (forceFresh) {
                    focusedWindowBounds = null
                }
                lastObservedKeyboardTop = currentKeyboardTop()
                val bounds = Rect()
                editable.getBoundsInScreen(bounds)
                focusedFieldBounds = bounds
                // 앵커 진단용 노드 정보 (v0.8.15) — 위치 판정에는 쓰지
                // 않고 기록만 한다.
                focusedFieldClassName = editable.className?.toString()
                focusedFieldPackage = editable.packageName?.toString() ?: rootPackage
                // 앵커 기준은 마이크 아이콘까지 포함하는 입력 바 영역
                // (v0.2.34). 캡처 실측: 텍스트 칸이나 안쪽 컨테이너를
                // 기준으로 잡으면 버튼이 바를 반쯤 덮어 마이크 아이콘을
                // 가린다. v0.8.13 앵커는 이 바 영역의 상단을 세로
                // 기준으로 쓰고, 가로는 화면 엣지 기준으로 따로 정한다.
                val barResult = computeBarBounds(editable, bounds, focusedWindowBounds)
                focusedAnchorBounds = barResult.bounds
                focusedAnchorClassName = barResult.nodeClassName
                focusedAnchorIsBar = barResult.isBarContainer
                val key = fieldKeyOf(editable, root)
                // 같은 필드가 움직인 경우(키보드 개폐·스크롤·창 크기
                // 변화)의 추종 판정용으로, 통보 전의 키를 기억해 둔다.
                val previousKey = focusLink.focusedFieldKey
                if (key != previousKey) {
                    // 필드가 바뀌면 이전 필드의 보정 서명은 무효 —
                    // 새 필드에서는 보정이 다시 허용된다 (v0.8.17).
                    lastCorrectedSignature = null
                    lastCorrectedY = null
                }
                applyFocusActions(focusLink.onFocusChanged(key))
                if (key == previousKey &&
                    focusLink.state != FocusLinkStateMachine.State.NO_FOCUS &&
                    floatingView.visibility == View.VISIBLE
                ) {
                    // 같은 필드에 머무는 동안의 재평가 — 상태 기계는 같은
                    // 키 재통보에 액션을 내지 않으므로, 앵커만 새 bounds로
                    // 다시 맞춘다 (v0.2.27 필드 추종). 앵커를 걸 수
                    // 없으면(빈 영역·bounds 없음) 분리 대기 폴백으로
                    // 물러난다. 과대 bounds는 v0.8.15부터 anchorIconSmart
                    // 안의 추정 경로가 처리하므로 여기서 따로 다루지
                    // 않는다.
                    if (!anchorIconSmart()) {
                        anchorIconDetached()
                    }
                    refreshOverlayLayout()
                    scheduleAnchorCorrection()
                }
            }
            focused?.recycle()
        } catch (e: Exception) {
            Log.w(TAG, "포커스 필드 조회 실패", e)
        } finally {
            root.recycle()
        }
    }

    /**
     * 필드 식별 키 — 같은 필드인지의 판정용. bounds는 키보드가 오르내릴
     * 때마다 흔들려 넣지 않는다.
     */
    private fun fieldKeyOf(node: AccessibilityNodeInfo, root: AccessibilityNodeInfo): String {
        val pkg = node.packageName?.toString()
            ?: root.packageName?.toString() ?: ""
        val viewId = try {
            node.viewIdResourceName ?: ""
        } catch (e: Exception) {
            ""
        }
        val cls = node.className?.toString() ?: ""
        return "$pkg|${node.windowId}|$viewId|$cls"
    }

    /**
     * 진행 중인 준비만 중단한다. 기존 abandon 플래그 경로(cancelDictation)를
     * 그대로 타며, 캡처가 이미 시작된 뒤에는 건드리지 않는다.
     */
    private fun abortFocusPreparation() {
        disarmPrepTimeout()
        if (routingPending || startCuePending) {
            cancelDictation()
        }
    }

    /** 준비 타임아웃을 건다 — 만료되면 준비를 해제하고 대기 상태로 돌아간다. */
    private fun armPrepTimeout() {
        disarmPrepTimeout()
        val runnable = Runnable {
            prepTimeoutRunnable = null
            Log.i(TAG, "포커스 준비 타임아웃 — 준비를 해제하고 대기 상태로 돌아감")
            applyFocusActions(focusLink.onPreparationFailed())
        }
        prepTimeoutRunnable = runnable
        idleHandler.postDelayed(runnable, PREP_TIMEOUT_MS)
    }

    private fun disarmPrepTimeout() {
        prepTimeoutRunnable?.let { idleHandler.removeCallbacks(it) }
        prepTimeoutRunnable = null
    }

    /**
     * 타이핑 가드 (v0.2.26): 준비 중에 포커스 필드의 텍스트가 바뀌면
     * 사용자가 키보드로 입력하기 시작한 것으로 보고 준비를 취소한다.
     * 말글 자신의 삽입 유예 구간(selfInsertGuardUntilMs) 안의 변경은
     * 사용자 입력으로 보지 않는다.
     */
    private fun handleTextChanged(event: AccessibilityEvent) {
        if (focusLink.state != FocusLinkStateMachine.State.PREPARING) return
        if (SystemClock.uptimeMillis() < selfInsertGuardUntilMs) return
        val source = event.source ?: return
        try {
            val root = rootInActiveWindow ?: return
            val key = try {
                fieldKeyOf(source, root)
            } finally {
                root.recycle()
            }
            if (key == focusLink.focusedFieldKey) {
                Log.i(TAG, "준비 중 타이핑 감지 — 준비를 취소함")
                applyFocusActions(focusLink.onPreparationFailed())
            }
        } catch (e: Exception) {
            Log.w(TAG, "텍스트 변경 이벤트 처리 실패", e)
        } finally {
            source.recycle()
        }
    }

    /**
     * 지금 창의 실제 화면 경계 (v0.8.17, 설화씨 소스 검토 반영).
     * API 30+에서는 [WindowManager.getCurrentWindowMetrics]의 bounds를
     * 쓴다 — getBoundsInScreen과 같은 전체 화면 좌표계(상태바·컷아웃
     * 포함)라, 종전 displayMetrics(앱 창 기준이라 폴더블 접힘/펼침과
     * targetSdk 35의 엣지 투 엣지에서 실제 배치 영역과 어긋날 수
     * 있다)보다 앵커 좌표의 기준으로 정확하다. metrics를 얻을 수
     * 없으면 displayMetrics로 폴백한다.
     */
    private fun currentScreenBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = windowManager
                val current = wm?.currentWindowMetrics?.bounds
                val maxBounds = wm?.maximumWindowMetrics?.bounds
                val picked = when {
                    current != null && maxBounds != null ->
                        if (maxBounds.width() > current.width() || maxBounds.height() > current.height())
                            maxBounds
                        else
                            current
                    current != null -> current
                    maxBounds != null -> maxBounds
                    else -> null
                }
                if (picked != null) return Rect(picked)
            } catch (e: Exception) {
                Log.w(TAG, "현재 창 metrics 조회 실패 — displayMetrics로 폴백", e)
            }
        }
        val metrics = resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    private fun screenWidthPx(): Int {
        val anchor = focusedAnchorBounds ?: focusedFieldBounds
        return AnchorMath.effectiveScreenWidth(
            metricsWidth = currentScreenBounds().width(),
            windowRight = focusedWindowBounds?.right,
            anchorRight = anchor?.right
        )
    }

    private fun screenHeightPx(): Int = currentScreenBounds().height()

    private fun clampButtonX(x: Int, viewWidth: Int): Int =
        AnchorMath.clampX(x, viewWidth, screenWidthPx())

    private fun clampButtonY(y: Int, viewHeight: Int): Int {
        val maxY = (screenHeightPx() - viewHeight).coerceAtLeast(0)
        return y.coerceIn(0, maxY)
    }

    /**
     * 앵커가 정해지기 전의 임시 기본 위치(설정된 쪽 엣지의 하단).
     * 오버레이를 붙인 직후에만 쓰이며, 이후 위치는 입력 박스 앵커나
     * 분리 대기 앵커가 상대 계산으로 정한다 (v0.8.13 — 절대 좌표
     * 저장·복원은 없다).
     */
    private fun placeButtonInitially() {
        val params = layoutParams ?: return
        // 임시 위치에는 실측 보정을 걸지 않는다 — 이후 앵커가 목표를
        // 새로 정한다 (v0.8.16).
        anchorTargetButtonBottom = null
        val metrics = resources.displayMetrics
        val pureX = edgeAnchoredX(floatingView.width)
        val pureY = clampButtonY(
            screenHeightPx() - floatingView.height -
                (DEFAULT_BOTTOM_MARGIN_DP * metrics.density).toInt(),
            floatingView.height
        )
        applyAnchorPosition(pureX, pureY, floatingView.width, floatingView.height)
        windowManager?.updateViewLayout(floatingView, params)
        // 직접 적용한 좌표도 레이아웃 키에 반영해 둔다 (v0.8.17).
        val (mw, mh) = measureOverlaySize()
        lastAppliedLayoutKey = listOf(params.x, params.y, mw, mh)
    }

    /** 현재 화면에 떠 있는 입력기(키보드) 창의 위쪽 경계. 없으면 null. */
    private fun currentKeyboardTop(): Int? {
        val minHeight = (80 * resources.displayMetrics.density).toInt()
        var top: Int? = null
        try {
            for (window in windows) {
                if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    val rect = Rect()
                    window.getBoundsInScreen(rect)
                    if (rect.height() > minHeight) {
                        top = if (top == null) rect.top else minOf(top, rect.top)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "키보드 창 조회 실패", e)
        }
        return top
    }

    // 키보드 회피 이동(updateKeyboardAvoidance, 2026-11-16~v0.8.12)은
    // v0.8.13에서 제거했다 — 입력 박스 기준 상대 앵커가 포커스 상태와
    // 분리 대기 상태 모두에서 위치를 소유하고, 키보드 개폐는 창 이벤트의
    // 포커스 재평가(refreshFocusedField)가 앵커 재계산으로 흡수한다.
    // 옛 회피 이동의 preKeyboardY 복원은 낡은 절대 Y로 되돌리는 동작이라
    // 상대 배치 사양과도 맞지 않았다.

    /** 녹음을 전사 없이 버린다 (취소 경로 공용). */
    private fun cancelDictation() {
        if (routingPending) {
            // 아직 녹음이 시작되지 않았다 — 라우팅이 끝나면 시작하지 않고 정리한다.
            abandonPendingRoute = true
            return
        }
        if (startCuePending) {
            // 아직 시작 안내 음성 재생 중이다 — 끝나면 시작하지 않고 정리한다.
            // 취소는 전사 없이 버리는 동작이라 종료 안내 음성은 재생하지 않는다
            // (취소 전용 긴 햅틱이 이미 구분 신호다).
            abandonStartCue = true
            return
        }
        if (!recording) return
        recording = false
        hideSourceLabel()
        val discarded = audioRecorder.stopRecording()
        BluetoothAudioRouter.release(this)
        if (discarded != null && discarded.exists()) discarded.delete()
        // 취소로 끝난 세션도 종료로 알린다 (v0.2.26) — 같은 필드에 머물면
        // 대기 상태로 가 자동 재준비를 막는다.
        applyFocusActions(focusLink.onSessionEnded())
    }

    /**
     * 녹음 중 버튼을 길게 누르고 있으면 발동하는 취소 안전장치 (2026-11-15).
     * 녹음을 전사 없이 버리고, 뒤이어 오는 ACTION_UP이 종료+전송으로
     * 이어지지 않도록 longPressFired를 세워 둔다. 취소는 시작·종료보다
     * 긴 햅틱으로 구분해 알린다.
     */
    private fun onLongPressCancel() {
        if (!recording && !routingPending && !startCuePending) return
        longPressFired = true
        cancelDictation()
        vibrateCancel()
    }

    /** 취소 전용 햅틱 — 시작·종료(50ms)보다 길게 울려 동작을 구분한다. */
    private fun vibrateCancel() {
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            vibrator.vibrate(
                VibrationEffect.createOneShot(
                    CANCEL_VIBRATION_DURATION_MS, VibrationEffect.DEFAULT_AMPLITUDE
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "취소 햅틱 실패", e)
        }
    }

    /**
     * 라벨 문구를 만든다: 첫 줄은 빨간 볼드 "R"(녹음 중), 둘째 줄은 소스를
     * 뜻하는 볼드 한 글자 — 블루투스 "B" / 휴대폰 마이크 "M".
     */
    private fun buildSourceLabelText(bluetooth: Boolean): CharSequence {
        val letter = if (bluetooth) "B" else "M"
        val text = SpannableString("R\n$letter")
        text.setSpan(
            ForegroundColorSpan(RECORD_MARK_COLOR),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            StyleSpan(Typeface.BOLD),
            0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return text
    }

    /**
     * 녹음 소스 표시를 오버레이에 붙인다 — 녹음이 끝날 때까지 계속 보인다.
     * v0.1.8의 토스트 방식은 배경 앱 상태(받아쓰기는 항상 다른 앱 위에서 동작)에서
     * One UI가 토스트를 띄우지 않거나, 떠도 2초 만에 사라져 놓치는 일이 있어 교체했다.
     * 호출은 터치 리스너(메인 스레드)에서만 이뤄진다.
     *
     * 표기 (2026-11-15 재원씨 사양): 긴 텍스트("🎙 블루투스") 대신 한 글자 볼드 —
     * 블루투스 = B, 휴대폰 마이크 = M. 그 위에 빨간 볼드 R(녹음 중 표시)을
     * 한 줄 더 얹는다. 라벨 자체가 녹음 중에만 보이므로 녹음이 끝나면
     * R도 함께 사라진다.
     *
     * 라벨은 버튼 위쪽에 있다(v0.1.11 — 버튼 아래는 누르는 손가락에 가려진다).
     * 창 gravity가 TOP|START라 params.y는 창 전체의 상단이므로, 라벨이 나타나
     * 창이 위로 커지는 만큼 params.y를 줄여야 버튼이 화면에서 제자리에 있다.
     * 라벨이 버튼보다 넓으면 가로 중앙 정렬 때문에 버튼 중심도 옆으로 밀리므로
     * params.x도 절반만큼 보정한다. 표시 전후로 오버레이를 직접 측정해
     * 차이만큼만 움직이므로, 필드 앵커가 정한 버튼 위치와도 충돌하지 않는다.
     */
    private fun showSourceLabel(bluetooth: Boolean) {
        if (!::sourceLabel.isInitialized) return
        val params = layoutParams ?: return
        sourceLabel.text = buildSourceLabelText(bluetooth)
        if (sourceLabel.visibility == View.VISIBLE) {
            refreshOverlayLayout()
            return
        }
        val before = measureOverlaySize()
        sourceLabel.visibility = View.VISIBLE
        val after = measureOverlaySize()
        params.y = clampButtonY(params.y - (after.second - before.second), after.second)
        params.x = clampButtonX(params.x + (before.first - after.first) / 2, after.first)
        refreshOverlayLayout()
    }

    private fun hideSourceLabel() {
        if (!::sourceLabel.isInitialized) return
        val params = layoutParams ?: return
        if (sourceLabel.visibility != View.GONE) {
            val before = measureOverlaySize()
            sourceLabel.visibility = View.GONE
            val after = measureOverlaySize()
            params.y = clampButtonY(params.y + (before.second - after.second), after.second)
            params.x = clampButtonX(params.x + (before.first - after.first) / 2, after.first)
            refreshOverlayLayout()
        }
    }

    /** wrap_content 오버레이의 자연 크기를 측정한다 (너비, 높이). */
    private fun measureOverlaySize(): Pair<Int, Int> {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        floatingView.measure(spec, spec)
        return floatingView.measuredWidth to floatingView.measuredHeight
    }

    /**
     * 라벨 표시/숨김으로 오버레이 크기가 바뀌면 WRAP_CONTENT 창 크기를
     * 다시 맞춘다. 단, 좌표·측정 크기가 마지막 적용과 전부 같으면
     * updateViewLayout 자체를 건너뛴다 (v0.8.17 진동 차단) — 같은
     * 값의 재적용은 화면을 바꾸지 않으면서 창 변경 이벤트를 다시
     * 일으켜, 재평가 → 재적용의 순환 고리를 만들기 때문이다. 보정
     * 적용 뒤 동일 상태에서 어떤 이벤트가 와도 위치가 다시 쓰이지
     * 않는 것은 이 가드가 보장한다.
     */
    private fun refreshOverlayLayout() {
        val params = layoutParams ?: return
        if (!::floatingView.isInitialized) return
        val (mw, mh) = measureOverlaySize()
        val key = listOf(params.x, params.y, mw, mh)
        if (key == lastAppliedLayoutKey) return
        try {
            windowManager?.updateViewLayout(floatingView, params)
            lastAppliedLayoutKey = key
        } catch (e: Exception) {
            Log.w(TAG, "오버레이 레이아웃 갱신 실패", e)
        }
    }

    private fun startDictation() {
        if (recording || routingPending || startCuePending) return
        // v0.2.22: 시작 탭이 접수됐다는 즉각 피드백. 라우팅·안내 게이트
        // 대기가 길어져도(콜드 스타트 최대 수 초) 사용자가 "눌렸는지"를
        // 바로 알 수 있게 한다. 녹음 시작 신호인 50ms 햅틱보다 짧은
        // 25ms로 구분한다 — 말할 시점의 신호는 여전히 시작 햅틱+안내다.
        vibrateTapAck()
        // 블루투스 마이크 우선 사용이 꺼져 있으면 기존처럼 즉시 폰 마이크로 시작한다.
        if (!settingsStore.useBluetoothMic) {
            beginRecording(bluetoothRouted = false)
            return
        }
        // 블루투스 라우팅은 SCO 연결 확인까지 시간이 걸릴 수 있어 비동기로 시도한다.
        // 라우팅이 확정된 뒤에야 녹음을 시작하고 햅틱을 울린다 — 그게 사용자가
        // 말하기 시작할 시점의 신호다. 장치가 없거나 확인이 안 되면 라우터가
        // false로 물러나고 기존대로 폰 내장 마이크로 녹음된다.
        routingPending = true
        abandonPendingRoute = false
        BluetoothAudioRouter.routeAsync(this) { routed ->
            routingPending = false
            if (abandonPendingRoute) {
                // 기다리는 동안 다시 탭했다 — 시작하지 않고 라우팅만 되돌린다.
                abandonPendingRoute = false
                BluetoothAudioRouter.release(this)
                // 포커스 연동 정산 (v0.2.26): 준비가 캡처 없이 끝났다.
                applyFocusActions(focusLink.onPreparationEndedWithoutRecording())
                return@routeAsync
            }
            beginRecording(bluetoothRouted = routed)
        }
    }

    /**
     * 라우팅이 끝난 뒤 실제로 녹음을 시작한다.
     * 단, 시작 안내 음성("Recording")을 먼저 끝까지 재생한 뒤에 AudioRecord를
     * 시작한다 — 안내 음성이 마이크에 들어가 전사되는 것을 막기 위해서다.
     * 재생이 실패하거나 타임아웃돼도 녹음 시작 자체는 막지 않는다.
     */
    private fun beginRecording(bluetoothRouted: Boolean) {
        startCuePending = true
        abandonStartCue = false
        playStartCue(viaCommunicationChannel = bluetoothRouted) { useBluetoothInput ->
            startCuePending = false
            if (abandonStartCue) {
                // 안내 음성이 재생되는 동안 다시 탭했다 —
                // 시작하지 않고 라우팅만 되돌린다.
                abandonStartCue = false
                BluetoothAudioRouter.release(this)
                // 포커스 연동 정산 (v0.2.26): 준비가 캡처 없이 끝났다.
                applyFocusActions(focusLink.onPreparationEndedWithoutRecording())
                return@playStartCue
            }
            // v0.2.22: 안내 게이트가 폰 스피커 폴백을 결정한 경우
            // (useBluetoothInput=false)에는 입력도 폰 마이크로 통일된다.
            beginRecordingNow(useBluetoothInput)
        }
    }

    /** 시작 안내 음성이 끝난 뒤 AudioRecord를 실제로 시작하고 햅틱을 울린다. */
    private fun beginRecordingNow(bluetoothRouted: Boolean) {
        if (!audioRecorder.startRecording(this, useVoiceCommunication = bluetoothRouted)) {
            BluetoothAudioRouter.release(this)
            showToast(uiString(R.string.toast_cannot_start_recording))
            // 포커스 연동 정산 (v0.2.26): 준비가 캡처 없이 끝났다.
            applyFocusActions(focusLink.onPreparationEndedWithoutRecording())
            return
        }
        recording = true
        // 포커스 연동 정산 (v0.2.26): 준비가 실제 캡처로 이어졌다 — 여기서부터
        // 세션 종료까지는 포커스가 빠져도 아이콘을 유지한다.
        applyFocusActions(focusLink.onPreparationSettledRecording())
        recordStartTime = System.currentTimeMillis()
        vibrateOnce()
        // 어느 마이크로 녹음되는지 알린다: 오버레이 라벨을 녹음 내내 띄우고,
        // 설정 화면에서 나중에도 확인할 수 있게 소스를 저장해 둔다 (v0.1.9).
        // 라우터 콜백의 boolean은 "연결이 확인된 경우만 true"라 그대로 믿을 수 있다 (v0.1.10).
        settingsStore.lastRecordingSource =
            if (bluetoothRouted) SettingsStore.SOURCE_BLUETOOTH else SettingsStore.SOURCE_PHONE
        showSourceLabel(bluetoothRouted)
    }

    private fun stopDictation() {
        if (routingPending) {
            // 방어적 가드 — 토글 흐름에서는 라우팅 대기 중 탭을 터치 리스너가
            // 직접 abandonPendingRoute로 처리하므로 보통 여기에 오지 않는다.
            abandonPendingRoute = true
            return
        }
        if (startCuePending) {
            // 방어적 가드 — 안내 음성 대기 중 탭은 터치 리스너가 직접
            // abandonStartCue로 처리하므로 보통 여기에 오지 않는다.
            abandonStartCue = true
            return
        }
        if (!recording) return
        recording = false
        hideSourceLabel()
        vibrateOnce()
        val durationSeconds =
            ((System.currentTimeMillis() - recordStartTime) / 1000).toInt().coerceAtLeast(1)
        val audioFile = audioRecorder.stopRecording()
        // 녹음이 완전히 멈춘 뒤에 종료 안내 음성("End")을 재생한다.
        // 전사 업로드(processAudio)와 병행해도 서로 간섭하지 않는다.
        // v0.2.19: 라우팅 해제는 종료 안내 재생이 끝난 뒤로 미룬다 —
        // 재생보다 먼저 통신 장치를 내리면 안내가 기본 장치로 폴백한다
        // (설화씨 리서치 채택 후보 ②). 예열 전환도 같은 이유다.
        val wasBluetooth =
            settingsStore.lastRecordingSource == SettingsStore.SOURCE_BLUETOOTH
        playEndCue(viaCommunicationChannel = wasBluetooth) {
            // 정상 종료는 링크를 예열로 되돌려 다음 받아쓰기를 빠르게 한다
            // (v0.2.2). 토글이 꺼져 있으면 종전대로 전부 해제한다.
            if (settingsStore.useBluetoothMic) {
                BluetoothAudioRouter.releaseToWarm(this)
            } else {
                BluetoothAudioRouter.release(this)
            }
        }
        if (audioFile == null) {
            showToast(uiString(R.string.toast_recording_file_failed))
            // 전사로 이어지지 않는 종료도 세션 종료로 알린다 (v0.2.26).
            applyFocusActions(focusLink.onSessionEnded())
            return
        }
        val energy = analyzeRecording(audioFile)
        if (energy.discard) {
            // 무음·잡음 녹음은 전사 서버로 보내지 않고 조용히 버린다 —
            // Whisper가 무음·잡음 구간에 "감사합니다" 같은 환각을 뱉는 것을
            // 원천 차단하기 위해서다 (2026-11-18 실기기 실증, 2026-11-19
            // EV6 실차에서 실내 소음만으로 기존 피크/RMS 게이트가 뚫려
            // 프레임 단위 발화 비율 판정을 추가했다). 토스트도 띄우지
            // 않는다: 실수로 짧게 눌렀다 뗀 경우 사용자는 아무 일도 없던
            // 것처럼 느끼는 게 맞다.
            Log.i(TAG, "무음/잡음 녹음으로 판정 — 전사 없이 버림")
            if (audioFile.exists()) audioFile.delete()
            // 전사로 이어지지 않는 종료도 세션 종료로 알린다 (v0.2.26).
            applyFocusActions(focusLink.onSessionEnded())
            return
        }
        // 전사 큐 등록 (v0.8): 녹음을 보존 폴더로 옮겨 기록을 남기고
        // 큐에 넣는다. 전사는 워커가 한 건씩 순차 처리하므로, 앞 전사가
        // 끝나기 전에 다음 녹음을 시작해도 서로 덮어쓰지 않는다.
        val keptFile = moveToPendingDir(audioFile)
        if (keptFile == null) {
            // 보존 폴더로 옮기지 못한 경우에만 종전 경로로 즉시 처리한다.
            Log.w(TAG, "녹음 보존 이동 실패 — 즉시 전사로 폴백")
            scope.launch {
                processAudioNow(audioFile, durationSeconds, energy, entryId = null)
            }
            return
        }
        val entry = transcriptionStore.addQueued(
            durationSec = durationSeconds,
            model = settingsStore.model,
            audioPath = keptFile.absolutePath,
        )
        enqueueTranscription(entry.id, keptFile, durationSeconds, energy)
    }

    /** 기록 탭에서 실패한 전사를 다시 큐에 넣는다 (v0.8). */
    private fun enqueueRetry(entryId: Long): Boolean {
        if (!::transcriptionStore.isInitialized) return false
        val entry = transcriptionStore.entry(entryId) ?: return false
        if (entry.status != TranscriptionStore.Status.FAILED) return false
        val file = entry.audioPath?.let { File(it) }
        if (file == null || !file.exists()) {
            transcriptionStore.update(
                entryId,
                TranscriptionStore.Status.FAILED,
                error = uiString(R.string.error_recording_file_missing),
                audioPath = null,
            )
            return false
        }
        transcriptionStore.update(
            entryId, TranscriptionStore.Status.QUEUED, error = null
        )
        enqueueTranscription(entryId, file, entry.durationSec, null)
        return true
    }

    /** 녹음 파일을 캐시 폴더에서 보존 폴더(filesDir/pending_audio)로 옮긴다. 실패하면 null. */
    private fun moveToPendingDir(audioFile: File): File? {
        return try {
            val dir = File(filesDir, "pending_audio")
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, audioFile.name)
            if (audioFile.renameTo(dest)) {
                dest
            } else {
                audioFile.copyTo(dest, overwrite = true)
                audioFile.delete()
                dest
            }
        } catch (e: Exception) {
            Log.w(TAG, "녹음 보존 이동 실패", e)
            null
        }
    }

    /** 전사 작업을 큐에 넣고 워커가 없으면 깨운다. */
    private fun enqueueTranscription(
        entryId: Long,
        audioFile: File,
        durationSeconds: Int,
        energy: RecordingEnergy?,
    ) {
        synchronized(transcribeQueue) {
            transcribeQueue.addLast(
                TranscribeJob(entryId, audioFile, durationSeconds, energy)
            )
        }
        refreshTranscribeBusy()
        startTranscribeWorkerIfNeeded()
    }

    /**
     * 전사 워커: 큐에서 한 건씩 꺼내 순차로 처리한다. 동시에 두 건이
     * 서버로 올라가거나 삽입 순서가 뒤바뀌는 일이 없게 하는 게 목적이라,
     * 워커는 프로세스 안에서 하나만 돈다.
     */
    private fun startTranscribeWorkerIfNeeded() {
        synchronized(transcribeQueue) {
            if (transcribeWorkerRunning) return
            transcribeWorkerRunning = true
        }
        scope.launch {
            while (true) {
                val job = synchronized(transcribeQueue) {
                    if (transcribeQueue.isEmpty()) {
                        transcribeWorkerRunning = false
                        null
                    } else {
                        transcribeQueue.removeFirst()
                    }
                } ?: break
                refreshTranscribeBusy()
                try {
                    processTranscriptionJob(job)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "전사 작업 처리 중 예외 (entry=${job.entryId})", e)
                    transcriptionStore.update(
                        job.entryId,
                        TranscriptionStore.Status.FAILED,
                        error = uiString(R.string.error_processing, e.message ?: ""),
                    )
                }
                refreshTranscribeBusy()
            }
            refreshTranscribeBusy()
        }
    }

    /** 큐 작업 한 건의 실제 처리: 상태를 전사 중으로 올리고 전사·삽입까지 마친다. */
    private suspend fun processTranscriptionJob(job: TranscribeJob) {
        transcriptionStore.update(
            job.entryId, TranscriptionStore.Status.PROCESSING, error = null
        )
        val energy = job.energy ?: analyzeRecording(job.audioFile)
        processAudioNow(job.audioFile, job.durationSeconds, energy, entryId = job.entryId)
    }

    /** 녹음 1건의 에너지 분석 결과 — 무음·잡음 게이트(1차)와 전사 후 폐기 판정(2차)에 함께 쓴다. */
    private data class RecordingEnergy(
        val durationMs: Long,
        val peak: Int,
        val rms: Double,
        /** 배경(프레임 RMS 중앙값)의 [SPEECH_FRAME_NOISE_MULT]배 또는 절대 하한보다 큰 프레임 비율 — 발화 버스트의 존재 지표. */
        val speechFrameRatio: Double,
        /** 프레임 RMS 중앙값 — 배경 소음 수준의 추정값. */
        val noiseFloor: Double,
        /** 전사 자체를 하지 않고 버릴 녹음인지 (게이트 1차). */
        val discard: Boolean,
        /** 음성 에너지가 약해, 전사 결과가 상용구 단독이면 환각으로 보고 버릴 수준인지 (게이트 2차). */
        val lowSpeechEnergy: Boolean,
    )

    /**
     * 녹음 파일의 에너지를 분석해 발화 유무를 판정한다 (v0.2.18에서 프레임
     * 단위 분석으로 교체).
     *
     * 교체 이유: 종전 피크/RMS 전체 판정은 "절대 무음"만 걸렀다. 그런데
     * 2026-11-19 EV6 실차에서는 아무 말도 하지 않았는데 차량 실내 소음만으로
     * 피크·RMS가 임계값을 넘어 게이트가 뚫렸고, Whisper가 만든 "감사합니다"
     * 환각이 자동 발송됐다. 실내 소음·주행음 같은 정상(定常) 잡음은 에너지
     * 총량이 커도 시간축으로는 평탄하고, 실제 발화는 배경보다 확실히 큰
     * 프레임(버스트)이 섞인다 — 그래서 100ms 프레임 단위로 나눠 배경
     * (중앙값) 대비 버스트 프레임의 비율을 본다.
     *
     * 판정 (모두 보수적으로 — 작은 목소리가 잘리지 않는 쪽으로):
     * - 길이가 [MIN_SEND_DURATION_MS] 미만이면 음성 여부와 무관하게 버린다.
     *   토글 탭~탭 사이에 한 단어를 담기에는 물리적으로 모자란 길이다.
     * - 절대 무음: 피크가 [SILENCE_PEAK_MAX] 이하이고 전체 RMS도
     *   [SILENCE_RMS_MAX] 이하 (종전 규칙 유지).
     * - 평탄 잡음: 배경 자체가 크지 않은데(중앙값 ≤ [FLAT_NOISE_FLOOR_MAX])
     *   버스트 프레임 비율이 [MIN_SPEECH_FRAME_RATIO] 미만이고, 가장 큰
     *   프레임도 [FLAT_PEAK_FRAME_MAX]에 못 미치고, 상위 5% 프레임조차
     *   배경의 [FLAT_P95_RATIO_MAX]배를 넘지 않을 때만 "발화 없음"으로
     *   본다. 조건이 하나라도 어긋나면 발화 가능성을 인정해 통과시킨다 —
     *   특히 배경이 큰(고속 주행 등) 환경에서는 이 규칙을 적용하지 않고
     *   전사 후 판정(2차)에 맡긴다.
     * 파일을 읽다 실패하면 음성이 있는 쪽(전송)으로 기운다 — 게이트가
     * 정상 녹음을 먹는 사고를 막기 위해서다.
     */
    private fun analyzeRecording(file: File): RecordingEnergy {
        // 판정 실패 시의 폴백 — 버리지 않고, 2차 판정도 걸지 않는다.
        val fallback = RecordingEnergy(
            durationMs = 0, peak = 0, rms = 0.0,
            speechFrameRatio = 1.0, noiseFloor = 0.0,
            discard = false, lowSpeechEnergy = false,
        )
        return try {
            val pcmBytes = file.length() - WAV_HEADER_BYTES
            if (pcmBytes <= 0L) {
                return RecordingEnergy(0, 0, 0.0, 0.0, 0.0, discard = true, lowSpeechEnergy = true)
            }
            val durationMs = pcmBytes * 1000 / PCM_BYTES_PER_SECOND
            var peak = 0
            var sumSquares = 0.0
            var sampleCount = 0L
            val frameRms = ArrayList<Double>()
            var frameSumSquares = 0.0
            var frameSamples = 0
            fun pushSample(sample: Int) {
                val v = abs(sample)
                if (v > peak) peak = v
                val d = sample.toDouble()
                sumSquares += d * d
                sampleCount++
                frameSumSquares += d * d
                frameSamples++
                if (frameSamples >= FRAME_SAMPLES) {
                    frameRms.add(sqrt(frameSumSquares / frameSamples))
                    frameSumSquares = 0.0
                    frameSamples = 0
                }
            }
            FileInputStream(file).use { input ->
                // WAV 헤더를 건너뛴다. skip은 요청보다 적게 건너뛸 수 있어 반복한다.
                var toSkip = WAV_HEADER_BYTES.toLong()
                while (toSkip > 0) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0) break
                    toSkip -= skipped
                }
                val buffer = ByteArray(8192)
                var pendingLow = -1 // 청크 경계에 걸친 샘플의 하위 바이트
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    var i = 0
                    if (pendingLow >= 0 && read > 0) {
                        pushSample((buffer[0].toInt() shl 8) or pendingLow)
                        pendingLow = -1
                        i = 1
                    }
                    while (i + 1 < read) {
                        pushSample(
                            (buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)
                        )
                        i += 2
                    }
                    if (i < read) pendingLow = buffer[i].toInt() and 0xFF
                }
            }
            if (frameSamples > 0) {
                frameRms.add(sqrt(frameSumSquares / frameSamples))
            }
            if (sampleCount == 0L) {
                return RecordingEnergy(
                    durationMs, 0, 0.0, 0.0, 0.0, discard = true, lowSpeechEnergy = true
                )
            }
            val rms = sqrt(sumSquares / sampleCount)
            val sorted = frameRms.sorted()
            val noiseFloor = if (sorted.isEmpty()) 0.0 else sorted[sorted.size / 2]
            val peakFrame = sorted.lastOrNull() ?: 0.0
            val p95Frame = if (sorted.isEmpty()) 0.0
                else sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
            val speechThreshold = maxOf(SPEECH_FRAME_RMS_MIN, noiseFloor * SPEECH_FRAME_NOISE_MULT)
            val speechFrames = frameRms.count { it >= speechThreshold }
            val speechRatio =
                if (frameRms.isEmpty()) 0.0 else speechFrames.toDouble() / frameRms.size
            val absoluteSilent = peak <= SILENCE_PEAK_MAX && rms <= SILENCE_RMS_MAX
            val flatNoise = frameRms.size >= MIN_FRAMES_FOR_FLAT_TEST &&
                noiseFloor <= FLAT_NOISE_FLOOR_MAX &&
                speechRatio < MIN_SPEECH_FRAME_RATIO &&
                peakFrame < FLAT_PEAK_FRAME_MAX &&
                (noiseFloor <= 0.0 || p95Frame / noiseFloor < FLAT_P95_RATIO_MAX)
            val discard = durationMs < MIN_SEND_DURATION_MS || absoluteSilent || flatNoise
            val lowSpeechEnergy = speechRatio < LOW_SPEECH_RATIO || rms <= LOW_SPEECH_RMS_MAX
            Log.i(
                TAG,
                "녹음 에너지: duration=${durationMs}ms peak=$peak rms=${"%.1f".format(rms)} " +
                    "floor=${"%.1f".format(noiseFloor)} peakFrame=${"%.1f".format(peakFrame)} " +
                    "speechRatio=${"%.3f".format(speechRatio)} discard=$discard low=$lowSpeechEnergy"
            )
            RecordingEnergy(durationMs, peak, rms, speechRatio, noiseFloor, discard, lowSpeechEnergy)
        } catch (e: Exception) {
            Log.w(TAG, "무음 판정 실패 — 전송 쪽으로 진행", e)
            fallback
        }
    }

    /** 환각 판정용 정규화 — 글자·숫자만 남기고 소문자로 접는다. */
    private fun normalizeForHallucination(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    private val serverPromptNormalized: String by lazy {
        normalizeForHallucination(SERVER_PROMPT_HINT)
    }

    /**
     * 전사 결과가 Whisper 환각 특유의 형태인지 본다 (게이트 2차의 문형 판정).
     *
     * "감사합니다" 같은 문구 자체를 막는 게 아니다 — 이 판정은
     * [RecordingEnergy.lowSpeechEnergy]가 함께 성립할 때만 폐기로 이어진다.
     * 재원씨가 실제로 또렷이 말한 "감사합니다"는 발화 버스트가 잡혀 에너지
     * 조건에서 걸러지지 않는다. 대상은 두 가지뿐이다:
     * - 상용구 단독: 정규화한 전문이 [HALLUCINATION_STOCK_PHRASES]와
     *   정확히 일치 (긴 문장 속에 섞인 경우는 해당 없음).
     * - 서버 프롬프트 에코: 전사문 전체가 서버가 주입하는 프롬프트 원문의
     *   부분 문자열로만 이뤄진 경우 (무음·잡음에서 프롬프트가 그대로
     *   되돌아오는 현상, 2026-11-14 실측).
     */
    private fun isHallucinationSuspect(text: String): Boolean {
        val n = normalizeForHallucination(text)
        if (n.isEmpty()) return false
        if (n in HALLUCINATION_STOCK_PHRASES) return true
        if (n.length >= PROMPT_ECHO_MIN_LEN && serverPromptNormalized.contains(n)) return true
        // 자막·광고 안내문 환각 (v0.2.37, 2026-12-10 실측): 무음에 가까운
        // 녹음에서 "자막 제공 및 … 광고를 포함하고 있습니다"가 반복형으로
        // 나왔다. 정확 일치로는 반복형을 못 잡으므로, 안내문 조각들을
        // 걷어내고 남는 게 없으면 환각으로 본다.
        var rest = n
        for (fragment in CAPTION_NOTICE_FRAGMENTS) {
            rest = rest.replace(fragment, "")
        }
        if (rest.isEmpty()) return true
        return false
    }

    /**
     * 시작 안내 음성("Recording")을 재생하고, 재생이 끝나면 [onFinished]를
     * 정확히 한 번 호출한다. 완료·오류·타임아웃 중 어느 경로로든 같은 마무리를
     * 타므로, 안내 음성 재생이 어떤 이유로 실패해도 녹음 시작이 막히지 않는다.
     *
     * [viaCommunicationChannel]이 true(블루투스 라우팅 확정)면 음성을
     * USAGE_VOICE_COMMUNICATION으로 재생해, 라우터가 연결 확립 신호까지
     * 확인하고 열어 둔 바로 그 SCO 통신 채널로 내보낸다 (v0.2.3). 미디어
     * 스트림으로 재생하면 출력 경로가 따로 열리는 동안 첫 음절이 잘리는
     * 일이 있었다 (2026-11-18 실기기 실측). 폰 마이크 경로는 종전과 같은
     * 기본(미디어) 속성으로 재생한다.
     *
     * v0.2.4: 통신 채널 경로는 차량(EV6) 헤드유닛이 SCO 연결 신호 뒤에도
     * 실제 스피커 출력을 한 박자 늦게 여는 바람에 안내 앞부분이 여전히
     * 씹혔다 — 음성 앞에 무음 프리롤(700ms)을 같은 스트림에 붙여, 채널이
     * 열리는 구간이 무음을 먹게 했다.
     *
     * v0.2.5: 프리롤 700ms로도 EV6 첫 연결에서는 첫 음절이 잘렸다
     * (2026-11-18 실측). 고정 시간 연장은 차종마다 채널 개방 시간이 달라
     * 답이 못 되므로(재원씨 교정), [playStartCueWithFlowGate]가 무음
     * 스트림을 먼저 흘리며 재생 헤드가 실제로 전진하는지를 확인한 뒤에야
     * 음성을 내보내는 이벤트 기반 게이팅으로 교체했다.
     *
     * v0.2.6: v0.2.5의 게이트가 실기기에서 안내를 통째로 막은 회귀를
     * 수정했다 — 게이트 상한을 짧게 끊고, 확인 여부와 무관하게 음성을
     * 재생하며, 전체 절차를 바깥쪽 타임아웃보다 앞당긴 내부 마감으로
     * 묶는 fail-open 구조. 진단 경위는 [playStartCueWithFlowGate] 참조.
     *
     * v0.2.7: v0.2.6에서도 EV6 첫 연결에서는 시작 안내가 무음이었고
     * 종료 안내는 정상이었다. 헤드 전진은 폰 BT 스택의 프레임 소비일 뿐
     * 차량 스피커 경로 개방이 아니라는 가설로, 게이트 확인 직후 음성
     * 앞에 무음 꼬리([SPEAKER_LAG_TAIL_MS])를 같은 트랙에 추가해 스피커
     * 개방 시차 구간을 무음이 먹게 했다. 설계 근거는
     * [playCueWithFlowGate] 참조.
     *
     * v0.2.8: v0.2.7도 실기기에서 무음이었다. 코드 대조 분석
     * (analysis_v028_cue_regression.md)에서 '스피커 시차' 단독 가설은
     * 약하다고 판정됐고, 대신 두 구조적 후보가 남았다 — (1) 코루틴 시작
     * 기준 공유 마감이 늦게 시작된 소비 뒤에서 스트림 맨 끝의 음성을
     * 절단하는 구조, (2) 게이트의 트릭클 쓰기가 소비 개시 자체를 늦추는
     * 트랙 기아. 그래서 재생 구조를 분석 추천대로 바꾼다: 게이트는
     * 판정까지만 쓰고, 판정 종료 즉시 잔여 스트림을 전량 선행 쓰기하며,
     * 완료 대기 마감은 play() 시점 기준으로 잡고, 폴백은 마감 경과와
     * 무관하게 반드시 1회 실행한다. 꼬리는 이 구조 안에서 현행 900ms를
     * 유지한다 (근거는 [playCueWithFlowGate] 참조). 바깥쪽 타임아웃도
     * 통신 채널 경로는 내부 단계들의 설계 최악 합계보다 길게 잡아,
     * 안전망이 정상 재생을 끊지 않게 한다.
     *
     * v0.2.22: v0.2.9의 MediaPlayer 일원화로 안내는 들리게 됐지만, 콜드
     * 스타트에서는 여전히 첫 음절이 잘렸다 (2026-11-20·21 실차: PCM 개통
     * 826~1083ms 구간에서는 잘리고 570~681ms에서는 온전; 재생 시점의 실제
     * 출력 장치는 null이었고 preferred device 지정은 거부됐다 — 출력
     * 경로가 확정되기 전에 재생이 시작된 것이다). 통신 채널 경로는
     * [playBtCueWithStreamGate]가 단일 AudioTrack 연속 스트림으로
     * 재생한다 — 무음 프리롤을 계속 흘리며 세 신호(입력 PCM 개통·트랙의
     * SCO 라우팅 확정·재생 헤드의 버퍼 단위 전진)를 확인하고, 헤드유닛
     * 앰프 개방용 무음 패딩을 더 흘린 뒤에야 같은 트랙에 안내 PCM을
     * 이어 붙인다. 게이트 상한(약 2.5초)까지 SCO 라우팅이 확정되지
     * 않으면 채널로 무리하게 내보내지 않고 폰 스피커로 재생하며, 녹음
     * 입력도 폰 마이크로 통일해 [onFinished]에 알린다. 설계는 재원씨
     * 확정안(신호 기반 게이트, 고정 지연 금지)에 설화씨 교차검증
     * (단일 스트림·라우팅 판정·앰프 패딩·입출력 동시 개통·타임아웃 시
     * 입출력 통일)을 반영한 것이다.
     */
    private fun playStartCue(
        viaCommunicationChannel: Boolean,
        onFinished: (useBluetoothInput: Boolean) -> Unit
    ) {
        var finished = false
        // 마무리가 이미 끝난 뒤에는 스트림 게이트가 안내를 뒤늦게
        // 재생하지 않도록 하는 중단 플래그 (v0.2.18 도입, v0.2.22 게이트 공용).
        var cueAborted = false
        // 녹음 입력으로 블루투스 마이크를 쓸지 — 통신 채널로 재생하면
        // true 그대로지만, 게이트가 폰 스피커 폴백을 결정하면 false로
        // 바뀌어 입력도 폰 마이크로 통일된다 (v0.2.22).
        var effectiveBluetoothInput = viaCommunicationChannel
        // 폰 경로 안내음이 얻은 오디오 포커스 (v0.8.12) — 마무리에서 돌려준다.
        var phoneCueFocus: AudioFocusRequest? = null
        val finish = {
            if (!finished) {
                finished = true
                cueAborted = true
                abandonCueFocus(phoneCueFocus, "시작 안내")
                phoneCueFocus = null
                startCueTimeoutRunnable?.let { idleHandler.removeCallbacks(it) }
                startCueTimeoutRunnable = null
                releaseStartCuePlayer()
                onFinished(effectiveBluetoothInput)
            }
        }
        // 완료 콜백이 오지 않는 비정상 상황에서도 녹음이 영영 시작되지
        // 않도록 타임아웃으로 같은 마무리를 강제한다 (두 경로 공통).
        // 통신 채널 경로는 v0.2.8부터 내부 마감들이 play() 기준으로
        // 길어져, 종전 3초 안전망이 정상 재생 중인 트랙을 끊을 수 있다 —
        // 그래서 이 경로의 안전망은 내부 단계들의 설계 최악 합계
        // (디코딩 상한 + 본 재생 drain + 폴백 drain)보다 길게 잡는다.
        // 어디까지나 '콜백이 영영 오지 않을 때'의 최후 안전망이다.
        val timeout = Runnable { finish() }
        startCueTimeoutRunnable = timeout
        idleHandler.postDelayed(
            timeout,
            if (viaCommunicationChannel) BT_CUE_TIMEOUT_MS else START_CUE_TIMEOUT_MS
        )
        // v0.2.9: 시작 안내를 종료 안내와 같은 MediaPlayer 경로로 일원화.
        // v0.2.5~v0.2.8의 흐름 게이트(AudioTrack)는 실기기 4개 세션 전부에서
        // 재생 헤드가 전진하지 않아 completed=false로 끝났고 폴백도 돌지
        // 않아 안내가 버려졌다 (2026-11-18 2차 로그 덤프 확정 분석).
        // 반면 종료 안내는 MediaPlayer 경로로 항상 정상 재생됐다.
        // 통신 채널일 때는 USAGE_VOICE_COMMUNICATION 속성을 붙여 같은
        // MediaPlayer로 재생한다 — 게이트 판정 로직은 더 이상 쓰지 않는다.
        fun startPlayer(commChannel: Boolean, waitForScoOff: Boolean = false) {
            if (cueAborted) return
            if (waitForScoOff) {
                // SCO를 방금 내린 직후에는 미디어 라우팅이 아직 통신 장치에
                // 붙어 있을 수 있다 (v0.8.12) — SCO가 실제로 꺼질 때까지만
                // 짧게 폴링하고, 상한이 지나면 그대로 재생한다 (fail-open).
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val deadline = SystemClock.uptimeMillis() + SCO_OFF_WAIT_MAX_MS
                fun check() {
                    if (cueAborted) return
                    @Suppress("DEPRECATION")
                    val scoOn = try { am?.isBluetoothScoOn == true } catch (e: Exception) { false }
                    if (!scoOn || SystemClock.uptimeMillis() >= deadline) {
                        Log.i(TAG, "시작 안내(폰): SCO 해제 확인(scoOn=$scoOn) — 재생 시작")
                        startPlayer(commChannel, waitForScoOff = false)
                        return
                    }
                    idleHandler.postDelayed({ check() }, SCO_OFF_POLL_MS)
                }
                check()
                return
            }
            try {
                val player = MediaPlayer()
                startCuePlayer = player
                if (commChannel) {
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    // v0.2.19: USAGE만으로는 OS 기본 통신 장치로 나갈 수 있어,
                    // 라우터가 확정한 바로 그 장치를 preferred device로 못 박는다.
                    applyPreferredDevice(player, "시작 안내")
                } else {
                    // 폰 마이크 경로 (v0.8.12): 스피커+이어폰 동시 재생으로 묻힘을 막는다.
                    phoneCueFocus = requestCueFocus("시작 안내")
                    configurePhoneCuePlayers(player, R.raw.recording, "시작 안내")
                }
                player.setOnCompletionListener {
                    logRoutedDevice(player, "시작 안내 완료")
                    finish()
                }
                player.setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "시작 안내 음성 재생 오류 (what=$what, extra=$extra) — 안내 없이 시작")
                    finish()
                    true
                }
                val afd = resources.openRawResourceFd(R.raw.recording)
                if (afd == null) {
                    Log.w(TAG, "시작 안내 음성 리소스를 열 수 없음 — 안내 없이 시작")
                    finish()
                    return
                }
                afd.use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                player.setOnPreparedListener { prepared ->
                    try {
                        prepared.start()
                        logRoutedDevice(prepared, "시작 안내")
                    } catch (e: Exception) {
                        Log.w(TAG, "시작 안내 음성 재생 시작 실패 — 안내 없이 시작", e)
                        finish()
                    }
                }
                player.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "시작 안내 음성 재생 실패 — 안내 없이 시작", e)
                finish()
            }
        }
        // v0.2.22: 통신 채널 경로는 단일 AudioTrack 연속 스트림 게이트가
        // 재생한다 (playBtCueWithStreamGate). MediaPlayer 경로는 폰 마이크
        // 재생, 게이트의 폰 스피커 폴백, 스트림 게이트 실패 시의 폴백으로
        // 남는다.
        if (viaCommunicationChannel) {
            playBtCueWithStreamGate(
                isAborted = { cueAborted },
                onPlayedOnChannel = { finish() },
                onFallbackToPhone = {
                    // SCO 라우팅 미확정 — 라우팅을 먼저 내리고 폰 스피커로
                    // 재생한다. 입력도 폰 마이크로 통일된다 (finish가
                    // effectiveBluetoothInput=false를 전달).
                    BluetoothAudioRouter.release(this)
                    effectiveBluetoothInput = false
                    startPlayer(commChannel = false, waitForScoOff = true)
                },
                onFailed = { startPlayer(commChannel = true) }
            )
        } else {
            startPlayer(commChannel = false)
        }
    }

    /**
     * 시작 안내를 단일 AudioTrack 연속 스트림으로 재생한다 (v0.2.22,
     * 설화씨 교차검증 반영). 통신 채널(USAGE_VOICE_COMMUNICATION) 트랙
     * 하나를 열고, 무음 PCM을 계속 흘리며 아래 세 신호가 갖춰지기를
     * 기다렸다가, 같은 트랙에 안내 PCM을 이어 붙여 재생한다. 프리롤과
     * 본 안내를 별도 플레이어 인스턴스로 나누지 않는 것이 핵심이다 —
     * 첫 트랙을 stop/release하는 순간 BT HAL 유휴 전환·버퍼 언더런으로
     * 차량 DSP의 뮤트 게이트가 다시 닫힐 수 있기 때문이다 (설화씨 지적
     * 위험 2).
     *
     * 세 신호 (전부 갖춰져야 통과):
     * 1. 입력 개통 — 출력 트랙과 *같은 시점*에 연 AudioRecord 프로브가
     *    첫 non-zero PCM 프레임을 읽은 순간을 물리 계층 개통으로 본다.
     *    입력을 뒤늦게 따로 열면 일부 헤드유닛에서 코덱 재협상
     *    (CVSD↔mSBC)·eSCO 재설정이 일어나 출력이 순간 끊길 수 있어
     *    (위험 3), 입출력은 반드시 함께 연다. 읽은 샘플은 전부 버린다.
     * 2. SCO 라우팅 확정 — 트랙의 routedDevice.type이
     *    TYPE_BLUETOOTH_SCO인지로 판정한다. Android 12+에서
     *    startBluetoothSco 계열 신호는 deprecated이고, routedDevice는
     *    믹서 연결 전까지 null이거나 내장 스피커로 잡히는 경우가 흔해
     *    (위험 4), 재생 시작 전에 이 값으로 확정 여부를 가린다.
     * 3. 헤드 전진 — 재생 헤드가 트랙 버퍼 전체(bufferSizeInFrames)
     *    만큼 전진한 것을 본다. 헤드 전진은 HAL 공유 버퍼로 프레임이
     *    넘어간 시점일 뿐 헤드유닛 앰프의 뮤트 해제(보통 150~350ms)를
     *    반영하지 못하므로(위험 1), 조건 충족 뒤에도 무음 패딩
     *    ([AMP_PADDING_MS])을 더 흘리고 나서야 안내를 이어 붙인다.
     *
     * 상한([OUTPUT_GATE_CAP_MS], 약 2.5초)까지의 분기:
     * - SCO 라우팅이 확정된 경우: 나머지 신호가 덜 갖춰졌더라도 같은
     *   채널로 그대로 재생한다 (fail-open).
     * - SCO 라우팅이 확정되지 않은 경우: 채널로 무리하게 내보내지
     *   않는다. [onFallbackToPhone]을 불러 라우팅 해제 + 폰 스피커
     *   재생으로 전환하고, 녹음 입력도 폰 마이크로 통일한다 — 안내만
     *   폰 스피커로 새고 입력은 BT로 붙는 입출력 불일치(위험 5)를
     *   막기 위해서다.
     *
     * 디코딩·트랙 생성 자체가 실패하면 [onFailed]로 MediaPlayer 폴백
     * (v0.2.9 경로)에 맡긴다. 중단([isAborted])되면 어떤 콜백도 부르지
     * 않고 정리만 한다 — 마무리는 바깥쪽 타임아웃이 맡는다.
     *
     * 경위 메모: 단일 트랙 스트리밍은 v0.2.5~v0.2.8 흐름 게이트의
     * 구조이기도 하며, 당시에는 실기기에서 안내 무음으로 실패해
     * v0.2.9에서 MediaPlayer로 일원화한 이력이 있다. 이번 구조가 그때와
     * 다른 점은 (1) 게이트 기준이 라우팅 확정+버퍼 전량 전진+입력 개통
     * 으로 엄격해졌고 (2) 미확정 시 채널을 떠나 스피커로 빠지는 분기가
     * 있으며 (3) 디코딩을 재생 예산 밖에서 끝내고 완료 대기를 append
     * 시점 기준으로 잡는다는 것이다. 채택은 설화씨 교차검증에 따른
     * 것이며, 최종 판정은 실기기 검증으로 한다.
     */
    private fun playBtCueWithStreamGate(
        isAborted: () -> Boolean,
        onPlayedOnChannel: () -> Unit,
        onFallbackToPhone: () -> Unit,
        onFailed: () -> Unit
    ) {
        val serviceContext: Context = this
        Thread {
            val gateStart = SystemClock.uptimeMillis()
            val gateDeadline = gateStart + OUTPUT_GATE_CAP_MS
            val inputOpened = java.util.concurrent.atomic.AtomicBoolean(false)
            val stopReader = java.util.concurrent.atomic.AtomicBoolean(false)
            var outcome: (() -> Unit)? = null
            var track: AudioTrack? = null
            var voiceAppended = false

            // 입력 프로브 — 출력 트랙과 같은 시점에 AudioRecord를 연다.
            // 첫 non-zero 프레임이 개통 신호이며, 읽은 샘플은 전부 버린다.
            val readerThread = Thread {
                var rec: AudioRecord? = null
                try {
                    val minBuffer = AudioRecord.getMinBufferSize(
                        PCM_PROBE_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    val bufferSize = if (minBuffer > 0) minBuffer else 4096
                    @Suppress("MissingPermission") // RECORD_AUDIO는 녹음 시작 전 이미 확인된 권한이다
                    val r = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        PCM_PROBE_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize
                    )
                    rec = r
                    if (r.state == AudioRecord.STATE_INITIALIZED) {
                        r.startRecording()
                        val buffer = ShortArray(320)
                        while (!stopReader.get()) {
                            val read = try {
                                r.read(buffer, 0, buffer.size)
                            } catch (e: Exception) {
                                break
                            }
                            if (read > 0) {
                                if (!inputOpened.get()) {
                                    var i = 0
                                    while (i < read) {
                                        if (buffer[i].toInt() != 0) {
                                            inputOpened.set(true)
                                            Log.i(TAG, "BT 안내 스트림 게이트: 입력 개통 확인 (첫 non-zero PCM)")
                                            break
                                        }
                                        i++
                                    }
                                }
                            } else if (read == AudioRecord.ERROR_INVALID_OPERATION ||
                                read == AudioRecord.ERROR_DEAD_OBJECT
                            ) {
                                break
                            }
                        }
                    } else {
                        Log.w(TAG, "BT 안내 스트림 게이트: 입력 프로브 초기화 실패 — 입력 신호 없이 진행")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "BT 안내 스트림 게이트: 입력 프로브 실패 — 입력 신호 없이 진행", e)
                } finally {
                    try {
                        rec?.stop()
                    } catch (e: Exception) {
                        // 정지 실패는 무시 — 해제에서 정리된다
                    }
                    try {
                        rec?.release()
                    } catch (e: Exception) {
                        // 해제 실패는 무시
                    }
                }
            }
            readerThread.name = "malgeul-cue-input-probe"
            readerThread.start()

            try {
                val decodeStartedAt = System.currentTimeMillis()
                val pcm = decodeRawCueToPcm(R.raw.recording)
                Log.i(
                    TAG,
                    "BT 안내 디코딩: ${if (pcm != null) "완료" else "실패"}, " +
                        "소요 ${System.currentTimeMillis() - decodeStartedAt}ms"
                )
                if (pcm == null) {
                    outcome = onFailed
                } else {
                    val (sampleRate, voiceBytes) = pcm
                    val chunkFrames = sampleRate * FLOW_GATE_CHUNK_MS / 1000
                    val minBuffer = AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    // 버퍼는 무음 800ms 분량 — 헤드가 이 버퍼 전체만큼
                    // 전진한 것을 흐름 확정의 기준으로 쓴다.
                    val bufferBytes = maxOf(minBuffer, (chunkFrames * 2 * 8).toInt())
                    val bufferFrames = (bufferBytes / 2).toLong()
                    val audioTrack = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build()
                        )
                        .setBufferSizeInBytes(bufferBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    track = audioTrack
                    startCueTrack = audioTrack
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val device = BluetoothAudioRouter.selectedDevice(serviceContext)
                            if (device != null) {
                                val ok = audioTrack.setPreferredDevice(device)
                                Log.i(
                                    TAG,
                                    "BT 안내 스트림: preferred device 지정 ${if (ok) "성공" else "거부"} — " +
                                        "${device.productName} (type=${device.type})"
                                )
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "BT 안내 스트림: preferred device 지정 실패 — 기본 라우팅으로 재생", e)
                        }
                    }
                    audioTrack.play()
                    val silenceChunk = ByteArray((chunkFrames * 2).toInt())
                    var framesWritten = 0L
                    var conditionsMetAt = 0L
                    var lastRoutedSco = false
                    var appendCue = false
                    var fellBack = false
                    var aborted = false

                    // 조건 단계 — 무음을 계속 흘리며 세 신호를 확인한다.
                    while (true) {
                        if (isAborted()) {
                            aborted = true
                            break
                        }
                        val now = SystemClock.uptimeMillis()
                        val head = audioTrack.playbackHeadPosition.toLong()
                        val routedSco = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            try {
                                // v0.8.12: BLE 헤드셋 세션은 라우팅 타입이 SCO가 아니라
                                // TYPE_BLE_HEADSET이라, 종전 판정만으로는 게이트를 영원히
                                // 통과하지 못하고 폰 폴백으로 떨어졌다.
                                val routedType = audioTrack.routedDevice?.type
                                routedType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                        routedType == AudioDeviceInfo.TYPE_BLE_HEADSET)
                            } catch (e: Exception) {
                                false
                            }
                        } else {
                            // routedDevice를 확인할 수 없는 구형 기종에서는
                            // 이 신호를 통과로 본다 (실사용 기기는 전부 해당 없음).
                            true
                        }
                        lastRoutedSco = routedSco
                        if (conditionsMetAt == 0L && inputOpened.get() && routedSco &&
                            head >= bufferFrames
                        ) {
                            conditionsMetAt = now
                            Log.i(
                                TAG,
                                "BT 안내 스트림 게이트: 조건 충족 (입력 개통·SCO 라우팅·" +
                                    "헤드 $head/${bufferFrames}프레임), ${now - gateStart}ms"
                            )
                        }
                        if (conditionsMetAt != 0L && now >= conditionsMetAt + AMP_PADDING_MS) {
                            appendCue = true
                            break
                        }
                        if (now >= gateDeadline) {
                            if (lastRoutedSco) {
                                Log.w(
                                    TAG,
                                    "BT 안내 스트림 게이트: 상한 도달, 라우팅은 확정 — " +
                                        "채널로 그대로 재생 (fail-open)"
                                )
                                appendCue = true
                            } else {
                                Log.w(
                                    TAG,
                                    "BT 안내 스트림 게이트: 상한 도달, SCO 라우팅 미확정 — " +
                                        "폰 스피커 폴백으로 전환"
                                )
                                fellBack = true
                            }
                            break
                        }
                        if (framesWritten - head < chunkFrames * 2) {
                            writeAllToTrack(audioTrack, silenceChunk)
                            framesWritten += chunkFrames
                        }
                        Thread.sleep(FLOW_GATE_SAMPLE_MS)
                    }

                    when {
                        aborted -> Unit // outcome 없음 — 바깥쪽 타임아웃이 마무리를 맡는다
                        fellBack -> outcome = onFallbackToPhone
                        appendCue -> {
                            // 같은 트랙에 안내 PCM을 이어 붙인다 — 트랙을
                            // 새로 열지 않으므로 뮤트 게이트가 다시 닫히지 않는다.
                            writeAllToTrack(audioTrack, voiceBytes)
                            voiceAppended = true
                            framesWritten += voiceBytes.size / 2
                            val drainDeadline = System.currentTimeMillis() +
                                (voiceBytes.size / 2) * 1000L / sampleRate + CUE_DRAIN_MARGIN_MS
                            val completed = waitForTrackDrain(audioTrack, framesWritten, drainDeadline)
                            Log.i(
                                TAG,
                                "BT 안내 재생(스트림 게이트): completed=$completed, " +
                                    "head=${audioTrack.playbackHeadPosition}/${framesWritten}프레임, " +
                                    "소요 ${System.currentTimeMillis() - gateStart}ms"
                            )
                            outcome = onPlayedOnChannel
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "BT 안내 스트림 게이트 예외", e)
                // 음성이 이미 나간 뒤의 예외에서 MediaPlayer로 다시 재생하면
                // 안내가 두 번 나가므로, 그 경우에는 재생한 것으로 마친다.
                outcome = if (voiceAppended) onPlayedOnChannel else onFailed
            }

            // 정리 — 본 녹음의 AudioRecord와 경합하지 않도록, 콜백을
            // 부르기 전에 프로브와 트랙을 먼저 내리고 여유를 둔다
            // (v0.2.19/0.2.20의 프로브 정리 순서와 같은 이유).
            stopReader.set(true)
            try {
                readerThread.join(300)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            releaseCueTrack(track)
            try {
                Thread.sleep(PCM_PROBE_RELEASE_GRACE_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val finalOutcome = outcome
            if (finalOutcome != null) {
                idleHandler.post {
                    if (!isAborted()) finalOutcome()
                }
            }
        }.apply {
            name = "malgeul-bt-cue-gate"
            start()
        }
    }

    /**
     * 시작 안내를 통신 채널로 재생하되, 음성보다 먼저 무음 스트림을 흘려
     * 오디오 프레임이 상대 기기로 실제로 흐르기 시작했음을 재생 헤드
     * 전진으로 확인한 뒤에야 음성을 내보낸다 (v0.2.5, 흐름 게이트).
     *
     * 차량 헤드유닛은 SCO 연결 확립 신호가 온 뒤에도 실제 스피커 출력까지
     * 한 박자가 더 걸려, 신호만 믿고 바로 재생하면 안내의 첫부분이
     * 씹힌다 (2026-11-18 폴드8·EV6 실측). v0.2.4의 고정 무음 프리롤
     * (700ms)도 EV6 첫 연결에서는 부족했고, 프리롤을 더 늘리는 방식은
     * 차종마다 채널 개방 시간이 달라 범용 해법이 못 된다 (재원씨 교정).
     * 그래서 판정을 시간이 아니라 사건으로 바꾼다: 같은 AudioTrack
     * 스트림에 무음을 청크 단위로 흘리며 [AudioTrack.getPlaybackHeadPosition]을
     * 샘플링해, 두 샘플 사이에서 헤드가 실제로 증가하면 프레임이 상대
     * 기기로 흐르기 시작한 것으로 확정한다. 확인 절차 자체가 채널을
     * 데우는 동안 차량 쪽 출력 램프도 지나가므로, 음성은 열린 채널로
     * 온전히 나간다. 상시 연결 기기(메타 안경 등)에서는 헤드가 곧바로
     * 전진해 확인이 첫 샘플에서 끝나므로 안내 지연도 거의 없다.
     * EV6 전용 분기가 아니라 모든 블루투스 통신 채널 경로에 적용된다.
     *
     * v0.2.6 — v0.2.5의 시작 안내 무음 회귀 수정. v0.2.5에서는 게이트
     * 대기와 재생 완료 대기가 같은 마감(시작 + [START_CUE_TIMEOUT_MS])에
     * 묶여 있어, 게이트가 확인되지 않은 채 상한까지 가면 음성이 버퍼에
     * 쓰이자마자 대기가 끝나고 트랙이 해제돼 폴백 재생 시간이 0이 됐다.
     * 또 바깥쪽(playStartCue)의 타임아웃이 게이트 도중 먼저 발화하면
     * 재생 중이던 트랙이 해제돼 안내가 통째로 사라졌다 (양쪽 폰 실측).
     * v0.2.6은 전체 절차를 내부 마감 하나로 묶는 fail-open으로 바꿨다.
     *
     * v0.2.8 — v0.2.6·v0.2.7도 실기기(EV6 첫 연결)에서 무음이었고, 코드
     * 대조 분석(analysis_v028_cue_regression.md)의 결론에 따라 시간
     * 구조를 다시 바꾼다:
     * - 음성 디코딩은 재생 예산 밖에서 먼저 끝낸다. v0.2.6부터 디코딩
     *   시간이 공유 마감 안에 포함돼 음성 절단을 앞당겼다 (분석 후보 5).
     * - 재생 완료 대기의 마감은 [playCueWithFlowGate]가 play() 시점
     *   기준으로 잡는다 — 코루틴 시작 기준의 공유 마감은 폐기한다.
     *   공유 마감은 소비가 늦게 시작될수록 스트림 맨 끝의 음성을
     *   정확히 잘라내는 구조였다 (분석 후보 2).
     * - 폴백(게이트 없는 즉시 재생)은 '시간이 남았을 때만'이라는
     *   v0.2.6/0.2.7의 조건을 없애고, 어떤 경로로 실패해도 — 내부
     *   단계가 오래 걸려 종전 마감을 넘긴 경우를 포함해 — 반드시
     *   1회 실행한다 (분석 후보 2의 결합 구멍 제거).
     *
     * 안내는 '지금부터 말하면 된다'는 시작 신호이므로 (2026-11-18 재원씨
     * 정립), 마무리는 음성이 실제로 다 재생된 뒤에 정확히 한 번 불려
     * 녹음 개시와의 동기화를 유지한다. 어느 단계에서 실패해도 [finish]로
     * 같은 마무리를 탄다 (종전 정책: 안내가 실패해도 녹음 시작은 막지
     * 않는다).
     */
    private fun playStartCueWithFlowGate(finish: () -> Unit) {
        scope.launch {
            try {
                val startedAt = System.currentTimeMillis()
                var voicePcm: Pair<Int, ByteArray>? = null
                var played = false
                var fallbackAttempted = false
                try {
                    // 디코딩은 재생 예산 밖에서 먼저 끝낸다 (v0.2.8).
                    // 소요 시간을 로그로 남겨, 디코딩이 느린 것이 원인의
                    // 일부인지 실차 로그만으로 판정할 수 있게 한다.
                    val decodeStartedAt = System.currentTimeMillis()
                    voicePcm = decodeRawCueToPcm(R.raw.recording)
                    Log.i(
                        TAG,
                        "BT 안내 디코딩: ${if (voicePcm != null) "완료" else "실패"}, " +
                            "소요 ${System.currentTimeMillis() - decodeStartedAt}ms"
                    )
                    val pcm = voicePcm
                    if (pcm == null) {
                        Log.w(TAG, "시작 안내 음성 디코딩 실패 — 폴백 재생으로 진행")
                    } else {
                        played = playCueWithFlowGate(pcm)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "시작 안내 음성(흐름 게이트) 재생 실패 — 폴백 재생으로 진행", e)
                }
                if (!played) {
                    // fail-open 폴백: 게이트 없이 즉시 재생을 반드시 한 번
                    // 시도한다. v0.2.6/0.2.7에는 '내부 마감이 남았을 때만'
                    // 이라는 조건이 있어, 본 재생이 마감을 다 소진한
                    // 정확히 그 실패 케이스에서 폴백 자체가 실행되지
                    // 않았다 (v0.2.8에서 제거).
                    fallbackAttempted = true
                    played = try {
                        val pcm = voicePcm
                        if (pcm != null) {
                            Log.i(TAG, "BT 안내 폴백 재생 시도 (게이트 없음)")
                            playCueImmediately(pcm)
                        } else {
                            Log.i(TAG, "BT 안내 폴백 재생 시도 (MediaPlayer)")
                            playCueViaMediaPlayer()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "시작 안내 음성 폴백 재생 실패 — 안내 없이 시작", e)
                        false
                    }
                }
                Log.i(
                    TAG,
                    "BT 안내 처리 종료: played=$played, 폴백 시도=$fallbackAttempted, " +
                        "소요 ${System.currentTimeMillis() - startedAt}ms"
                )
            } finally {
                idleHandler.post { finish() }
            }
        }
    }

    /**
     * 흐름 게이트 판정을 거친 뒤 안내를 재생한다 (v0.2.8에서 재생 구조
     * 재편). 단계는 셋이다:
     * 1. 게이트 — 무음 청크를 트릭클로 흘리며 헤드 전진을 확인한다.
     *    단, 게이트의 역할은 '판정'까지만이다. 판정이 끝나는 즉시
     *    (확인 성공·[FLOW_GATE_MAX_MS] 상한 도달·playState 이탈 종료
     *    모두) 다음 단계로 넘어간다.
     * 2. 전량 선행 쓰기 — 잔여 스트림(무음 꼬리 전량 + 음성)을 v0.2.4
     *    처럼 블로킹으로 한 번에 써 넣는다. v0.2.5부터의 트릭클 급이는
     *    소비가 시작되기 전에 트랙이 거의 빈 상태로 오래 머물러, 특정
     *    스택에서 소비 개시 자체를 늦추는 트랙 기아 후보였다 (분석
     *    후보 3). 게이트가 끝난 뒤에는 트랙을 가득 채운 상태로 소비를
     *    기다리는 쪽이 v0.2.4의 실측(들림)과도 정합한다.
     * 3. 완료 대기 — 마감은 코루틴 시작이 아니라 play() 시점 기준
     *    '전체 스트림 길이 + [CUE_DRAIN_MARGIN_MS]'로 잡는다.
     *    v0.2.6/0.2.7의 공유 마감은 소비 시작이 늦을수록 스트림 맨
     *    끝의 음성을 정확히 잘라내는 구조였다 (분석 후보 2).
     *
     * 무음 꼬리([SPEAKER_LAG_TAIL_MS])는 900ms 그대로 유지한다.
     * 분석은 '스피커 시차 단독 가설'을 약하다고 판정했지만, 꼬리를
     * 늘리는 것만 금지했을 뿐이다. 판단 근거: (1) 꼬리가 해로웠던
     * 기전은 공유 마감 안에서의 음성 후행 배치였고, play() 기준
     * 마감이 전체 스트림을 보장하는 새 구조에서는 그 기전이 사라진다.
     * (2) 쓰기 패턴과 무음 길이를 동시에 바꾸면 실차 판정이 어느
     * 쪽 때문인지 가릴 수 없으므로, 이번에는 분석이 지목한 구조
     * (트릭클·공유 마감)만 바꾸고 무음 총량은 v0.2.7과 같게 둔다.
     * (3) 게이트 확인 후에도 남는 잔여 시차(v0.2.4에서 700ms 프리롤
     * 뒤 첫 음절이 잘린 실측)를 덮을 무음 자체는 여전히 필요하다.
     *
     * 끝까지 재생했으면 true, 도중에 실패했으면 false.
     */
    private fun playCueWithFlowGate(pcm: Pair<Int, ByteArray>): Boolean {
        val (sampleRate, voiceBytes) = pcm
        var track: AudioTrack? = null
        return try {
            // 게이트 구간에 흘릴 무음의 상한은 게이트 상한만큼만 잡는다 —
            // 버퍼는 게이트 무음·스피커 시차 꼬리·음성을 전부 담을 수 있게
            // 해 쓰기가 막히지 않게 한다.
            val gateFrames = sampleRate * FLOW_GATE_MAX_MS / 1000
            val tailFrames = sampleRate * SPEAKER_LAG_TAIL_MS / 1000
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(
                    maxOf(
                        minBuffer,
                        ((gateFrames + tailFrames + voiceBytes.size / 2) * 2).toInt()
                    )
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = audioTrack
            startCueTrack = audioTrack
            var framesWritten = 0L
            audioTrack.play()
            val playStartedAt = System.currentTimeMillis()

            // 1단계 — 흐름 게이트 (판정까지만): 무음 청크를 흘리며 재생
            // 헤드가 실제로 전진하는지 확인한다. SCO 연결 신호만으로는
            // 확정으로 보지 않는다 — 헤드가 두 샘플 사이에서 증가해야
            // 프레임이 상대 기기로 흐르기 시작한 것이다. 무음은 헤드보다
            // 청크 2개 분량까지만 앞서 쌓는다 — 이 단계의 목적은 판정이지
            // 스트림을 채우는 것이 아니기 때문이다 (채우기는 판정 직후
            // 2단계 전량 쓰기가 맡는다). 상한은 짧게(FLOW_GATE_MAX_MS)
            // 끊는다 — 확인이 늦어져도 본 재생 시작이 그만큼 밀리지
            // 않게 하기 위해서다.
            val chunkFrames = sampleRate * FLOW_GATE_CHUNK_MS / 1000
            val silenceChunk = ByteArray((chunkFrames * 2).toInt())
            val gateDeadline = playStartedAt + FLOW_GATE_MAX_MS
            var flowConfirmed = false
            var previousHead = audioTrack.playbackHeadPosition.toLong()
            while (System.currentTimeMillis() < gateDeadline &&
                framesWritten < gateFrames
            ) {
                if (audioTrack.playState != AudioTrack.PLAYSTATE_PLAYING) break
                val head = audioTrack.playbackHeadPosition.toLong()
                if (head > previousHead && head > 0) {
                    flowConfirmed = true
                    break
                }
                previousHead = head
                if (framesWritten - head < chunkFrames * 2) {
                    writeAllToTrack(audioTrack, silenceChunk)
                    framesWritten += chunkFrames
                }
                Thread.sleep(FLOW_GATE_SAMPLE_MS)
            }
            val gateFramesWritten = framesWritten
            val gateElapsedMs = System.currentTimeMillis() - playStartedAt
            if (flowConfirmed) {
                Log.i(
                    TAG,
                    "BT 안내 흐름 확인: ${gateElapsedMs}ms, " +
                        "head=${audioTrack.playbackHeadPosition}"
                )
            } else {
                Log.w(
                    TAG,
                    "BT 안내 흐름 미확인: ${gateElapsedMs}ms, " +
                        "head=${audioTrack.playbackHeadPosition} — " +
                        "확인 없이 안내 재생 (fail-open)"
                )
            }

            // 2단계 — 전량 선행 쓰기 (v0.2.8). 판정이 끝났으므로, 남은
            // 스트림(꼬리 무음 전량 + 음성)을 블로킹으로 한 번에 써 넣어
            // 트랙을 가득 채운 상태로 소비를 기다린다 — v0.2.4가 들렸던
            // 방식이며, 거의 빈 트랙이 오래 머무는 트릭클 급이 구간은
            // 여기서 끝난다. 꼬리는 예산으로 깎지 않고 전량을 쓴다:
            // play() 기준 마감이 전체 스트림을 보장하므로 깎을 이유가
            // 없고, 적용값은 로그로 남겨 실차 판정에 쓴다.
            val prewriteStartedAt = System.currentTimeMillis()
            if (tailFrames > 0) {
                writeAllToTrack(audioTrack, ByteArray((tailFrames * 2).toInt()))
                framesWritten += tailFrames
            }
            Log.i(
                TAG,
                "BT 안내 스피커 시차 꼬리: 적용 ${tailFrames * 1000 / sampleRate}ms " +
                    "(상수 SPEAKER_LAG_TAIL_MS=${SPEAKER_LAG_TAIL_MS}ms)"
            )
            writeAllToTrack(audioTrack, voiceBytes)
            framesWritten += voiceBytes.size / 2
            Log.i(
                TAG,
                "BT 안내 전량 쓰기 완료: 총 ${framesWritten}프레임 " +
                    "(게이트 무음 ${gateFramesWritten}프레임 + 꼬리 ${tailFrames}프레임 + " +
                    "음성 ${voiceBytes.size / 2}프레임), " +
                    "소요 ${System.currentTimeMillis() - prewriteStartedAt}ms"
            )

            // 3단계 — 재생 헤드가 전체 프레임 끝까지 갈 때까지 기다린다.
            // 마감은 play() 시점 + 전체 스트림 길이 + 여유
            // ([CUE_DRAIN_MARGIN_MS])다 — 소비가 늦게 시작해도 그 여유
            // 안에서는 음성이 마감 뒤로 밀려 잘리지 않는다.
            val streamMs = framesWritten * 1000 / sampleRate
            val drainDeadline = playStartedAt + streamMs + CUE_DRAIN_MARGIN_MS
            val completed = waitForTrackDrain(audioTrack, framesWritten, drainDeadline)
            Log.i(
                TAG,
                "BT 안내 재생(흐름 게이트): completed=$completed, " +
                    "head=${audioTrack.playbackHeadPosition}/${framesWritten}프레임, " +
                    "소요 ${System.currentTimeMillis() - playStartedAt}ms"
            )
            completed
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 음성(흐름 게이트) 재생 중 예외 — 폴백으로 진행", e)
            false
        } finally {
            releaseCueTrack(track)
        }
    }

    /**
     * 게이트 없이 안내 음성만 새 트랙에 바로 써서 재생한다 (fail-open
     * 폴백). 완료 대기의 마감은 이 트랙의 play() 시점 + 음성 길이 +
     * 여유([CUE_DRAIN_MARGIN_MS])로 잡는다 — 호출 시점과 무관하게
     * 음성 전체가 나갈 시간을 보장한다 (v0.2.8). 끝까지 재생했으면
     * true를 돌려준다.
     */
    private fun playCueImmediately(pcm: Pair<Int, ByteArray>): Boolean {
        val (sampleRate, voiceBytes) = pcm
        var track: AudioTrack? = null
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer, voiceBytes.size))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = audioTrack
            startCueTrack = audioTrack
            audioTrack.play()
            val playStartedAt = System.currentTimeMillis()
            writeAllToTrack(audioTrack, voiceBytes)
            val voiceFrames = (voiceBytes.size / 2).toLong()
            val drainDeadline =
                playStartedAt + voiceFrames * 1000 / sampleRate + CUE_DRAIN_MARGIN_MS
            val completed = waitForTrackDrain(audioTrack, voiceFrames, drainDeadline)
            Log.i(
                TAG,
                "BT 안내 재생(폴백): completed=$completed, " +
                    "head=${audioTrack.playbackHeadPosition}/${voiceFrames}프레임"
            )
            completed
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 음성 폴백 재생 중 예외", e)
            false
        } finally {
            releaseCueTrack(track)
        }
    }

    /**
     * PCM 디코딩 자체가 실패했을 때의 최후 폴백 — 원본 mp3를 통신 채널
     * 속성 MediaPlayer로 재생한다. 대기는 이 폴백 자체의 시작 시점부터
     * [START_CUE_TIMEOUT_MS]까지로 잡는다 — 앞 단계가 오래 걸렸어도
     * 재생 시간이 깎이지 않는다 (v0.2.8). 끝까지 재생했으면 true를
     * 돌려준다.
     */
    private fun playCueViaMediaPlayer(): Boolean {
        val player = MediaPlayer()
        return try {
            startCuePlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            val afd = resources.openRawResourceFd(R.raw.recording)
            if (afd == null) {
                Log.w(TAG, "시작 안내 음성 리소스를 열 수 없음 (폴백)")
                return false
            }
            afd.use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            player.prepare()
            player.start()
            val deadline = System.currentTimeMillis() + START_CUE_TIMEOUT_MS
            while (player.isPlaying && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            val completed = !player.isPlaying
            Log.i(TAG, "BT 안내 재생(폴백 MediaPlayer): completed=$completed")
            completed
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 음성 폴백(MediaPlayer) 재생 중 예외", e)
            false
        } finally {
            try {
                player.release()
            } catch (e: Exception) {
                Log.w(TAG, "시작 안내 폴백 플레이어 해제 실패", e)
            }
            if (startCuePlayer === player) startCuePlayer = null
        }
    }

    /** 재생 헤드가 [totalFrames]까지 전진(전부 소비)할 때까지 기다린다. */
    private fun waitForTrackDrain(track: AudioTrack, totalFrames: Long, deadline: Long): Boolean {
        while (System.currentTimeMillis() < deadline) {
            if (track.playbackHeadPosition.toLong() >= totalFrames) return true
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                return track.playbackHeadPosition.toLong() >= totalFrames
            }
            Thread.sleep(50)
        }
        return track.playbackHeadPosition.toLong() >= totalFrames
    }

    /** 시작 안내용 AudioTrack을 정지·해제하고 등록을 푼다. */
    private fun releaseCueTrack(track: AudioTrack?) {
        if (track == null) return
        try {
            track.stop()
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 트랙 정지 실패", e)
        }
        try {
            track.release()
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 트랙 해제 실패", e)
        }
        if (startCueTrack === track) startCueTrack = null
    }

    /** AudioTrack에 바이트 전체를 쓴다 (부분 쓰기 반복). */
    private fun writeAllToTrack(track: AudioTrack, bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val written = track.write(bytes, offset, bytes.size - offset)
            if (written < 0) {
                throw IllegalStateException("AudioTrack 쓰기 오류: $written")
            }
            offset += written
        }
    }

    /**
     * res/raw 음성 파일을 16bit PCM으로 디코딩한다.
     * 반환: (샘플레이트, PCM 바이트). 실패하면 null.
     */
    private fun decodeRawCueToPcm(resId: Int): Pair<Int, ByteArray>? {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        return try {
            val afd = resources.openRawResourceFd(resId) ?: return null
            extractor = MediaExtractor()
            afd.use { extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            var format: MediaFormat? = null
            var trackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val out = java.io.ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            // 디코더가 멈춰 서 있어도 안내 전체가 매달리지 않게 상한을 둔다.
            val deadline = System.currentTimeMillis() + 2_000
            while (!outputDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer == null) {
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIndex, 0, size, extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                if (outIndex >= 0) {
                    val outBuffer = codec.getOutputBuffer(outIndex)
                    if (outBuffer != null && bufferInfo.size > 0) {
                        val chunk = ByteArray(bufferInfo.size)
                        outBuffer.position(bufferInfo.offset)
                        outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        outBuffer.get(chunk)
                        out.write(chunk)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            if (!outputDone || out.size() == 0) null else sampleRate to out.toByteArray()
        } catch (e: Exception) {
            Log.w(TAG, "안내 음성 디코딩 예외", e)
            null
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
                Log.w(TAG, "안내 음성 디코더 정지 실패", e)
            }
            try {
                codec?.release()
            } catch (e: Exception) {
                Log.w(TAG, "안내 음성 디코더 해제 실패", e)
            }
            try {
                extractor?.release()
            } catch (e: Exception) {
                Log.w(TAG, "안내 음성 추출기 해제 실패", e)
            }
        }
    }

    private fun releaseStartCuePlayer() {
        try {
            startCuePlayer?.release()
        } catch (e: Exception) {
            Log.w(TAG, "시작 안내 음성 플레이어 해제 실패", e)
        }
        startCuePlayer = null
        startCueTrack?.let { cueTrack ->
            try {
                cueTrack.stop()
            } catch (e: Exception) {
                Log.w(TAG, "시작 안내 트랙 정지 실패", e)
            }
            try {
                cueTrack.release()
            } catch (e: Exception) {
                Log.w(TAG, "시작 안내 트랙 해제 실패", e)
            }
        }
        startCueTrack = null
    }

    /**
     * 안내 큐 플레이어에 라우터가 확정한 통신 장치를 preferred device로
     * 지정한다 (v0.2.19). 지정할 장치가 없거나 실패하면 속성 기반 기본
     * 라우팅으로 재생한다 — 큐 재생 자체를 막지 않는다.
     */
    private fun applyPreferredDevice(player: MediaPlayer, label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val device = BluetoothAudioRouter.selectedDevice(this) ?: run {
            Log.i(TAG, "$label: 지정할 통신 장치 없음 — 기본 라우팅으로 재생")
            return
        }
        try {
            val ok = player.setPreferredDevice(device)
            Log.i(
                TAG,
                "$label: preferred device 지정 ${if (ok) "성공" else "거부"} — " +
                    "${device.productName} (type=${device.type}, id=${device.id})"
            )
        } catch (e: Exception) {
            Log.w(TAG, "$label: preferred device 지정 실패 — 기본 라우팅으로 재생", e)
        }
    }

    /** 재생 시작 직후 실제 라우팅된 출력 장치를 로그에 남긴다 (v0.2.19, 진단용). */
    private fun logRoutedDevice(player: MediaPlayer, label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            val routed = player.routedDevice
            Log.i(
                TAG,
                "$label: 실제 출력 장치 — ${routed?.productName} (type=${routed?.type}, id=${routed?.id})"
            )
        } catch (e: Exception) {
            Log.w(TAG, "$label: 실제 출력 장치 조회 실패", e)
        }
    }

/**
     * 폰 마이크 세션 안내음의 출력 구성 (v0.8.12). 종전 폰 경로는 속성·
     * 장치·포커스 지정이 전혀 없어 시스템 미디어 기본 출력을 따랐고,
     * 비활성 차량 A2DP가 기본으로 잡히면 안내음이 무음이었다
     * (2026-12-21 실차). 이제 USAGE_MEDIA+SPEECH를 명시하고, 짧은
     * 안내음이라 다른 소리를 끊지 않는 TRANSIENT_MAY_DUCK 포커스를
     * 요청한다(거부돼도 재생은 한다). 장치 지정은 [configurePhoneCuePlayers]가
     * 맡는다. 반환한 포커스 요청은 재생이 끝날 때 [abandonCueFocus]로
     * 돌려줘야 한다.
     */
    private fun phoneCueAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun requestCueFocus(label: String): AudioFocusRequest? {
        val attrs = phoneCueAttributes()
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var focusRequest: AudioFocusRequest? = null
        if (am != null) {
            try {
                val req = AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                val result = am.requestAudioFocus(req)
                focusRequest = req
                Log.i(
                    TAG,
                    "$label(폰): 오디오 포커스 " +
                        "${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "획득" else "거부($result) — 그래도 재생"}, " +
                        "미디어 볼륨 ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/" +
                        "${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}, 모드 ${am.mode}"
                )
            } catch (e: Exception) {
                Log.w(TAG, "$label(폰): 오디오 포커스 요청 실패 — 포커스 없이 재생", e)
            }
        }
        return focusRequest
    }

    /**
     * 폰 마이크 세션 안내음을 스피커+보조 이어폰에 동시 재생하도록 구성한다
     * (v0.8.12, 재원씨 확정). 폰은 착용 여부를 모르므로 한쪽만 고르면
     * 반대 상황에서 안 들린다. 본 플레이어([player])는 내장 스피커에
     * 못 박고 완료 판정도 스피커 쪽이 맡으며, 보조 장치(유선/USB·BLE·
     * 첫 번째 블루투스)가 있으면 별도 플레이어로 같은 안내음을 병행 재생한다.
     * 보조 쪽은 실패·지연이 녹음 시작/종료 흐름을 막지 않는 fail-open이라
     * 완료를 기다리지 않는다 (차든 이어셋이든 첫 번째 블루투스 + 스피커 보험).
     * API 26~27은 setPreferredDevice(MediaPlayer)가 없어 본 플레이어
     * 기본 라우팅+로그만 남긴다.
     */
    private fun configurePhoneCuePlayers(player: MediaPlayer, rawId: Int, label: String) {
        player.setAudioAttributes(phoneCueAttributes())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Log.i(TAG, "$label(폰): API ${Build.VERSION.SDK_INT} — preferred device 미지원, 기본 라우팅")
            return
        }
        val devices = BluetoothAudioRouter.phoneCueOutputDevices(this)
        applyCueDevice(player, devices.speaker, "$label(스피커)")
        devices.secondary?.let { playSecondaryPhoneCue(rawId, it, "$label(이어폰)") }
    }

    /** 안내음 플레이어에 지정 장치를 preferred device로 못 박는다 (v0.8.12). */
    private fun applyCueDevice(player: MediaPlayer, device: AudioDeviceInfo?, label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (device == null) {
            Log.i(TAG, "$label: 지정할 출력 장치 없음 — 기본 라우팅으로 재생")
            return
        }
        try {
            val ok = player.setPreferredDevice(device)
            Log.i(
                TAG,
                "$label: preferred device 지정 ${if (ok) "성공" else "거부"} — " +
                    "${device.productName} (type=${device.type}, id=${device.id})"
            )
        } catch (e: Exception) {
            Log.w(TAG, "$label: preferred device 지정 실패 — 기본 라우팅으로 재생", e)
        }
    }

    /**
     * 보조 이어폰 쪽 안내음 병행 재생 (v0.8.12). 본 흐름과 분리된
     * fire-and-forget이라 실패해도 녹음을 막지 않고, 블루투스 지연으로
     * 스피커 쪽보다 늦게 끝나도 잘리지 않는다. 완료·오류·상한 중 먼저
     * 오는 쪽에서 스스로 해제한다.
     */
    private fun playSecondaryPhoneCue(rawId: Int, device: AudioDeviceInfo, label: String) {
        try {
            val player = MediaPlayer()
            var released = false
            fun release() {
                if (released) return
                released = true
                try { player.release() } catch (e: Exception) {}
            }
            player.setAudioAttributes(phoneCueAttributes())
            applyCueDevice(player, device, label)
            player.setOnCompletionListener {
                logRoutedDevice(player, "$label 완료")
                release()
            }
            player.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "$label: 재생 오류 (what=$what, extra=$extra) — 스피커 쪽만으로 진행")
                release()
                true
            }
            val afd = resources.openRawResourceFd(rawId)
            if (afd == null) {
                Log.w(TAG, "$label: 안내 음성 리소스를 열 수 없음")
                release()
                return
            }
            afd.use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            player.setOnPreparedListener { prepared ->
                try {
                    prepared.start()
                    logRoutedDevice(prepared, label)
                } catch (e: Exception) {
                    Log.w(TAG, "$label: 재생 시작 실패", e)
                    release()
                }
            }
            player.prepareAsync()
            idleHandler.postDelayed({ release() }, SECONDARY_CUE_MAX_MS)
        } catch (e: Exception) {
            Log.w(TAG, "$label: 병행 재생 실패 — 스피커 쪽만으로 진행", e)
        }
    }

    /** 안내음 재생이 끝난 뒤 [requestCueFocus]에서 얻은 포커스를 돌려준다 (v0.8.12). */
    private fun abandonCueFocus(request: AudioFocusRequest?, label: String) {
        if (request == null) return
        try {
            (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
                ?.abandonAudioFocusRequest(request)
        } catch (e: Exception) {
            Log.w(TAG, "$label(폰): 오디오 포커스 반환 실패", e)
        }
    }

    /**
     * 종료 안내 음성("End")을 한 번 재생한다. 녹음은 이미 멈춘 상태라
     * 전사 업로드와 병행해도 되고, 재생 실패가 종료 흐름을 막지 않는다.
     * 재생이 끝나거나 오류가 나면 플레이어를 해제하고 [onFinished]를 부른다.
     *
     * v0.2.19 재작성 (설화씨 리서치 채택 후보 ②·③):
     * - 종전 MediaPlayer.create 기본 속성(USAGE_MEDIA)으로는 종료 안내가
     *   미디어 경로(블루투스 이어폰 A2DP 등)로 빠져, EV6+이어폰 병용 시
     *   "End"만 이어폰으로 들리던 실측(2026-11-19 20:49)의 원인이 됐다.
     *   블루투스로 녹음한 세션은 시작 안내와 같은 USAGE_VOICE_COMMUNICATION
     *   속성 + 확정 장치 preferred device로 재생한다.
     * - 라우팅 해제(release/releaseToWarm)는 호출자가 [onFinished]에서
     *   하도록 미뤘다 — 큐 재생보다 먼저 통신 장치를 내리면 큐가 기본
     *   장치로 폴백할 수 있기 때문이다. 콜백이 영영 안 오는 상황에
     *   대비해 안전 타임아웃으로도 [onFinished]를 강제한다.
     */
    private fun playEndCue(viaCommunicationChannel: Boolean, onFinished: () -> Unit) {
        // v0.2.20 (설화씨 검수 반영): MediaPlayer 콜백과 타임아웃이 서로
        // 다른 스레드에서 finish를 부를 수 있어 가드를 AtomicBoolean으로
        // 바꾸고, 정상 종료 시에는 대기 중인 타임아웃을 큐에서 제거한다.
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        // 폰 경로 안내음이 얻은 오디오 포커스 (v0.8.12) — 마무리에서 돌려준다.
        var phoneCueFocus: AudioFocusRequest? = null
        lateinit var timeoutRunnable: Runnable
        val finish = {
            if (finished.compareAndSet(false, true)) {
                idleHandler.removeCallbacks(timeoutRunnable)
                abandonCueFocus(phoneCueFocus, "종료 안내")
                phoneCueFocus = null
                releaseEndCuePlayer()
                onFinished()
            }
        }
        timeoutRunnable = Runnable { finish() }
        idleHandler.postDelayed(timeoutRunnable, END_CUE_TIMEOUT_MS)
        try {
            releaseEndCuePlayer()
            val player = MediaPlayer()
            endCuePlayer = player
            if (viaCommunicationChannel) {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                applyPreferredDevice(player, "종료 안내")
            } else {
                // 폰 마이크 경로 (v0.8.12): 시작 안내와 같은 동시 재생·포커스.
                phoneCueFocus = requestCueFocus("종료 안내")
                configurePhoneCuePlayers(player, R.raw.end, "종료 안내")
            }
            player.setOnCompletionListener {
                logRoutedDevice(player, "종료 안내 완료")
                finish()
            }
            player.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "종료 안내 음성 재생 오류 (what=$what, extra=$extra)")
                finish()
                true
            }
            val afd = resources.openRawResourceFd(R.raw.end)
            if (afd == null) {
                Log.w(TAG, "종료 안내 음성 리소스를 열 수 없음")
                finish()
                return
            }
            afd.use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            player.setOnPreparedListener { prepared ->
                try {
                    prepared.start()
                    logRoutedDevice(prepared, "종료 안내")
                } catch (e: Exception) {
                    Log.w(TAG, "종료 안내 음성 재생 시작 실패", e)
                    finish()
                }
            }
            player.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "종료 안내 음성 재생 실패", e)
            finish()
        }
    }

    private fun releaseEndCuePlayer() {
        try {
            endCuePlayer?.release()
        } catch (e: Exception) {
            Log.w(TAG, "종료 안내 음성 플레이어 해제 실패", e)
        }
        endCuePlayer = null
    }

    /**
     * 전사 한 건의 실제 처리 (v0.8에서 큐 워커가 호출하는 형태로 개편).
     *
     * [entryId]가 있으면 결과를 [TranscriptionStore]에 남긴다: 성공하면
     * 텍스트를 보관하고 오디오는 지우고, 실패하면 사유와 함께 오디오를
     * 남겨 기록 탭에서 다시 전사할 수 있게 한다. [entryId]가 null인
     * 경우는 보존 이동 실패 시의 폴백 경로로, 종전처럼 처리 후 지운다.
     */
    private suspend fun processAudioNow(
        audioFile: File,
        durationSeconds: Int,
        energy: RecordingEnergy,
        entryId: Long?,
    ) {
        // 실외 지연 개선 (v0.2.0): 업로드 전에 AAC(.m4a)로 압축한다.
        // 압축에 실패하거나 결과가 원본보다 크면 WAV 원본을 그대로 보낸다.
        // 압축 파일명도 녹음별 고유 이름에서 파생시킨다 (v0.8 — 고정
        // 이름이면 큐의 다른 건과 서로 덮어쓴다).
        val compressedFile = File(
            audioFile.parentFile,
            audioFile.nameWithoutExtension + ".m4a"
        )
        val uploadFile = if (AudioCompressor.compressWavToM4a(audioFile, compressedFile) &&
            compressedFile.length() in 1 until audioFile.length()
        ) {
            Log.i(
                TAG,
                "압축 업로드: ${audioFile.length()}B -> ${compressedFile.length()}B"
            )
            compressedFile
        } else {
            if (compressedFile.exists()) compressedFile.delete()
            audioFile
        }
        val result = try {
            apiClient.transcribe(uploadFile, durationSeconds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "전사 요청 예외", e)
            TranscribeResult.NetworkError
        }
        withContext(Dispatchers.Main) {
            var failureMessage: String? = null
            when (result) {
                is TranscribeResult.Success -> {
                    // 게이트 2차 (v0.2.18): 1차를 통과한 잡음이 전사에서
                    // 상용구 단독·프롬프트 에코로 돌아온 경우만 폐기한다.
                    // 문구 자체가 아니라 "약한 음성 에너지 + 환각 문형"의
                    // 결합 조건이라, 실제로 말한 상용구는 살아남는다.
                    if (energy.lowSpeechEnergy && isHallucinationSuspect(result.text)) {
                        Log.i(
                            TAG,
                            "전사 결과가 환각 문형 + 낮은 음성 에너지 — 삽입 없이 버림: '${result.text}'"
                        )
                        if (entryId != null) {
                            transcriptionStore.update(
                                entryId,
                                TranscriptionStore.Status.DONE,
                                text = result.text,
                                audioPath = null,
                                discarded = true,
                            )
                        }
                    } else {
                        insertText(result.text)
                        if (entryId != null) {
                            transcriptionStore.update(
                                entryId,
                                TranscriptionStore.Status.DONE,
                                text = result.text,
                                audioPath = null,
                            )
                        }
                    }
                }
                TranscribeResult.EmptyResult -> {
                    failureMessage = uiString(R.string.error_no_speech)
                    showToast(uiString(R.string.toast_no_speech))
                }
                TranscribeResult.NetworkError -> {
                    failureMessage = uiString(R.string.error_cannot_connect)
                    showToast(uiString(R.string.toast_cannot_connect))
                }
                is TranscribeResult.ServerError -> {
                    failureMessage = uiString(R.string.error_server, result.code)
                    showToast(uiString(R.string.toast_server_error, result.code))
                }
                is TranscribeResult.ConfigError -> {
                    // 주소 미설정·테일넷 밖 주소 등 (v0.2.24) — 사유를
                    // 적용 언어의 안내 문구로 해석해 보여 준다 (v0.8.7).
                    val message = AppLocale.problemString(
                        this@DictationAccessibilityService, result.problem
                    )
                    failureMessage = message
                    showToast(message)
                }
            }
            if (failureMessage != null && entryId != null) {
                // 실패한 건은 오디오를 남겨 재전사할 수 있게 한다 (히스토리 보존).
                transcriptionStore.update(
                    entryId,
                    TranscriptionStore.Status.FAILED,
                    error = failureMessage,
                )
            }
            if (compressedFile.exists()) compressedFile.delete()
            if (failureMessage == null || entryId == null) {
                if (audioFile.exists()) audioFile.delete()
            }
            // 세션 종료 (v0.2.26): 전사·삽입까지 끝났다. 포커스가 같은
            // 필드에 남아 있어도 자동으로 다시 준비하지 않는다. 단, 그
            // 사이에 사용자가 새 세션을 이미 시작했으면 그 세션의 종료
            // 통지에 맡긴다 — 낡은 종료가 새 세션 상태를 되돌리면 안 된다.
            if (!recording && !routingPending && !startCuePending) {
                applyFocusActions(focusLink.onSessionEnded())
            }
        }
    }

    /**
     * 포커스된 입력창에 전사 텍스트를 삽입한다.
     *
     * 0단계(최우선): 결과를 잃지 않도록 전사문을 클립보드에 먼저 넣어 둔다.
     * 뮤즈 앱처럼 입력칸이 접근성 트리에 표준 입력 노드로 잡히지 않는 앱에서는
     * 자동 삽입이 실패할 수 있는데, 그래도 사용자는 길게 눌러 붙여넣기로
     * 결과를 건질 수 있어야 한다 (2026-11-12 실측: 기존 순서는 포커스 확인이
     * 먼저라, 포커스를 못 잡으면 클립보드조차 남지 않았다).
     *
     * 이후 자동 삽입을 시도한다:
     * 1) 포커스 입력 노드에 ACTION_PASTE 후 실제 반영을 재확인한다
     *    (일부 앱은 paste가 true를 반환하고도 조용히 무시한다 — 삼성 노트·뮤즈 앱 실측).
     * 2) 포커스 노드가 없거나 편집 불가면 창 트리를 탐색해 편집 가능한 노드를 찾는다.
     * 3) 짧은 입력칸이면 ACTION_SET_TEXT로 직접 설정한다(긴 리치 문서는 서식 파괴 위험으로 제외).
     * 삽입이 확인된 경우에만 원래 클립보드를 지연 복원하고, 실패하면 전사문을
     * 클립보드에 남긴 채 긴 토스트로 수동 붙여넣기를 안내한다.
     */
    private fun insertText(text: String) {
        // 자가 삽입 가드 (v0.2.26): 아래 삽입으로 생길 텍스트 변경 이벤트를
        // 타이핑 가드가 사용자 입력으로 오인하지 않게 유예 구간을 연다.
        selfInsertGuardUntilMs = SystemClock.uptimeMillis() + SELF_INSERT_GUARD_MS
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // 전사로 덮기 전에 사용자의 기존 클립을 보관해 둔다.
        val previousClip: ClipData? = try {
            clipboard.primaryClip
        } catch (e: Exception) {
            null
        }
        // 0단계: 클립보드에 먼저 넣어 둔다.
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("dictation_result", text))
        } catch (e: Exception) {
            Log.w(TAG, "클립보드 설정 실패", e)
        }

        var inserted = false
        try {
            val rootNode = rootInActiveWindow
            if (rootNode != null) {
                var target = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (target == null || !target.isEditable) {
                    target?.recycle()
                    target = findEditableNode(rootNode)
                }
                if (target != null) {
                    inserted = tryInsertIntoNode(target, text)
                    if (inserted) {
                        // 자동 전송 probe가 같은 입력란을 위치로 다시 찾을 수
                        // 있게 기억해 둔다 (v0.2.11). 노드 자체는 아래에서
                        // recycle되므로 위치·패키지·전사문만 남긴다.
                        val b = Rect()
                        target.getBoundsInScreen(b)
                        lastInsertBounds = b
                        lastInsertPackage = rootNode.packageName?.toString()
                        lastInsertText = text
                    }
                    target.recycle()
                }
                rootNode.recycle()
            }
        } catch (e: Exception) {
            Log.e(TAG, "자동 삽입 중 예외", e)
        }

        if (inserted) {
            // 붙여넣기가 대상 앱에서 처리될 시간을 준 뒤 원래 클립보드를 되돌린다.
            // (대상 앱이 클립을 읽는 시점보다 복원이 빠르면 전사문이 아닌 옛 내용이 붙을 수 있어 짧은 지연을 둔다.)
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (previousClip != null) {
                        clipboard.setPrimaryClip(previousClip)
                    } else {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "클립보드 복원 실패", e)
                }
            }, CLIPBOARD_RESTORE_DELAY_MS)
        } else {
            // 전사문을 클립보드에 남겨 둔다 — 사용자가 길게 눌러 직접 붙여 넣을 수 있게.
            Log.w(TAG, "자동 삽입 실패 — 클립보드 폴백")
            showToastLong(uiString(R.string.toast_copied_to_clipboard))
        }

        // 삽입이 확인됐고 자동 전송이 켜져 있으면, 전송 버튼까지 눌러 발송을 마친다.
        // (2026-11-12 재원씨 지시: 운전 중 추가 조작 없이 전사 = 발송이 한 동작이어야 한다.
        //  인식률 자체는 앱이 어쩔 수 없는 영역이라, 고칠 수 있는 '보내기' 단계만 제거한다.)
        if (inserted && settingsStore.autoSend) {
            Handler(Looper.getMainLooper()).postDelayed({
                tryAutoSend(text, 1)
            }, AUTO_SEND_FIRST_DELAY_MS)
        }
    }

    /**
     * 삽입이 확인된 입력칸의 전송 버튼을 찾아 눌러 자동 전송한다.
     *
     * 판정 원칙:
     * 0) 확인-후-전송 (v0.2.3 보강): 전송 버튼을 누르기 전에, 대상 입력란의
     *    현재 텍스트에 전사문이 실제로 들어 있는지 먼저 확인한다. 종전에는
     *    입력란 노드를 위치(bounds) 참고로만 쓰고 텍스트를 읽지 않아서,
     *    삽입 확인 뒤 전송까지의 간격에 입력란 상태가 바뀌었거나 붙여넣기가
     *    조용히 무시된 경우에도 그대로 전송 클릭이 나갔다. 또 클릭 후 확인
     *    ("전사문이 사라졌는가")은 "처음부터 없었음"과 구분이 안 돼 성공으로
     *    오판할 수도 있었다. 전사문이 확인되지 않으면 전송을 누르지 않는다 —
     *    엉뚱한 내용(이전 문장 등)이 발송되는 사고를 막는 게 우선이다.
     *    탐색은 probeEditables가 트리 전체를 대상으로 하고, 입력란 노드
     *    자체가 잡히지 않는 경우(뮤즈 앱에서 실측된 형태)에는 삽입 시
     *    확인을 근거로 종전 방식을 유지하되 로그를 남긴다.
     * 1) 접근성 설명·텍스트에 전송 라벨(보내기·전송·Send)이 있는 클릭 가능 노드를 우선한다.
     * 2) 라벨이 없으면 입력칸과 같은 행, 오른쪽에 있는 작은 클릭 가능 아이콘 버튼을 차선으로 삼는다.
     * 3) 클릭 뒤 입력칸에서 전사문이 사라졌는지로 실제 전송을 확인한다.
     *    확인이 안 되면 재탐색 후 한 번만 더 시도하고, 그래도 안 되면 텍스트를 남긴 채 안내한다
     *    (중복 발송 방지를 위해 무작정 여러 번 누르지 않는다).
     * 실패 지점마다 이유를 로그로 남긴다 (v0.2.3) — 간헐 실패의 원인을
     * 실기기 로그로 가릴 수 있게 하기 위해서다.
     *
     * v0.2.23 보강 두 가지:
     * - IME 전송 액션 1순위: 전사문이 확인된 입력란 노드에 ACTION_IME_ENTER
     *   (편집기 액션 — 대개 '전송')를 먼저 수행하고, 성공 판정은 종전과
     *   같은 "입력란이 비워졌는가"로 한다. 액션이 거부되거나 비워지지
     *   않으면 아래 전송 버튼 경로로 폴백한다 ([imeTried]로 한 번만 시도).
     * - 라벨 대기 확대: 전송 버튼의 라벨(설명·텍스트)은 대상 앱이 삽입
     *   뒤늦게 붙이는 경우가 있어, 첫 탐색에서 라벨 확정 버튼이 없으면
     *   곧바로 실패하지 않고 [AUTO_SEND_LABEL_WAIT_INTERVAL_MS] 간격으로
     *   최대 [AUTO_SEND_LABEL_WAIT_MAX_ROUNDS]회까지 재탐색한다
     *   (2026-11-22 로그 분석 — unlabeled_no_tap 간헐 실패의 원인인
     *   라벨 노출 타이밍 레이스 대응). 대기 창이 끝나도 라벨이 없으면
     *   종전 경로(라벨 없는 후보 클릭 시도 → 눈먼 탭 금지)를 그대로 탄다.
     *
     * v0.2.25 보강:
     * - 긴 제스처 탭 재시도: 노드 클릭·짧은 좌표 탭까지 접수됐는데도 확인
     *   단계에서 "비워지지 않음"(not_cleared)이 되면, 곧바로 실패 처리하지
     *   않고 실제 터치에 가까운 지속 시간([LONG_GESTURE_TAP_DURATION_MS])의
     *   제스처 탭으로 한 번 더 눌러 본다 ([retrySendWithLongGesture]).
     *   2026-11-23 실사용에서 긴 전사가 이 형태로 실패한 것이 계기 —
     *   버튼을 못 찾은 게 아니라 눌렀는데 입력란이 반응하지 않은 케이스라,
     *   짧은 합성 탭(60ms)과 질적으로 다른 입력이 필요했다. 재시도는
     *   시도(attempt)당 1회만 하며([gestureRetried]), 누르기 직전에 전송
     *   버튼을 새로 확정(라벨 매칭 + 직전 위치와 근접)한 경우에만 탭한다 —
     *   확인 단계에서 "아직 안 보내짐"이 검증된 뒤에만 나가는 추가 입력이라
     *   중복 발송 위험은 종전 게이트와 같은 원리로 막는다.
     */
    private fun tryAutoSend(
        sentText: String,
        attempt: Int,
        probeRound: Int = 0,
        labelRound: Int = 0,
        imeTried: Boolean = false,
        gestureRetried: Boolean = false
    ) {
        // 실연결 확인 (v0.2.4): 이 인스턴스가 지금 시스템에 연결된 그
        // 인스턴스가 아니면(바인딩이 회수됐거나 새 인스턴스로 교체된 경우)
        // 전송을 시도해도 노드 조회·클릭이 조용히 실패할 뿐이다 — 종전에는
        // 이유를 모른 채 실패로만 남았다. 죽은 상태에서는 누르지 않고,
        // 사용자에게 접근성을 껐다 켜 달라고 알린다. 삽입된 텍스트는
        // 입력란에 그대로 남아 있다.
        if (liveInstance !== this) {
            Log.w(TAG, "자동 전송 보류 (시도 $attempt): 접근성 서비스 실연결이 끊겨 있음 (좀비 상태 의심)")
            showToastLong(uiString(R.string.toast_a11y_lost_autosend))
            return
        }
        try {
            val rootNode = rootInActiveWindow
            if (rootNode == null) {
                Log.w(TAG, "자동 전송 실패 (시도 $attempt): 활성 창 루트 노드 없음")
                onAutoSendFailed(attempt, sentText, "no_root")
                return
            }
            // 우리 앱 자신의 화면에서는 자동 전송을 시도하지 않는다.
            if (rootNode.packageName?.toString() == packageName) {
                rootNode.recycle()
                return
            }
            // 0) 확인-후-전송: 전송을 누르기 전에, 전사문을 실제로 품은
            //    입력란이 트리에 있는지 찾는다. 주 사용처인 뮤즈 앱은 입력칸이
            //    접근성 트리에 표준 입력 노드로 잡혔다 안 잡혔다 하는 앱이라
            //    (2026-11-12 실측) 포커스 노드 하나만 읽어서는 부족하다 —
            //    트리 전체의 편집 가능 노드를 훑어 전사문 보유 여부로 판정한다.
            val probe = probeEditables(rootNode, sentText)
            val editableBounds = probe.bounds
            if (!probe.verified && probe.anyEditable) {
                // 입력란은 있는데 전사문이 아직 안 보인다 — 단정하지 않고
                // 잠시 뒤 새 트리로 다시 본다 (v0.2.10). 2026-11-19 실측:
                // 삽입 확인 직후 probe만 text_absent로 실패하는 세션이 4회 중
                // 3회였고, 1회는 재시도(1.3초 뒤)에서 확인됐다 — 대상 앱의
                // 접근성 트리 반영이 삽입보다 늦는 형태다. 폴링 상한을
                // 다 쓰고도 안 보일 때만 종전대로 text_absent로 실패 처리한다.
                if (probeRound < AUTO_SEND_PROBE_MAX_ROUNDS) {
                    rootNode.recycle()
                    Handler(Looper.getMainLooper()).postDelayed({
                        tryAutoSend(sentText, attempt, probeRound + 1, labelRound, imeTried, gestureRetried)
                    }, AUTO_SEND_PROBE_INTERVAL_MS)
                    return
                }
                // 입력란들은 있는데 어느 곳에도 전사문이 없다 — 삽입이 다른
                // 곳으로 갔거나 조용히 무시된 상태다. 여기서 전송을 누르면
                // 엉뚱한 내용이 나갈 수 있어 누르지 않는다.
                Log.w(TAG, "자동 전송 실패 (시도 $attempt): 어떤 입력란에서도 전사문이 확인되지 않음 — 전송을 누르지 않음")
                Log.w(TAG, "탐지된 입력란: ${probe.sightings.joinToString(" | ").ifEmpty { "(없음)" }}")
                rootNode.recycle()
                onAutoSendFailed(attempt, sentText, "text_absent")
                return
            }
            if (!probe.verified) {
                // 편집 가능 노드 자체가 트리에 없는 경우 — 뮤즈 앱에서 실제로
                // 있는 형태다. 삽입 단계(insertText)가 이미 반영을 확인한
                // 뒤에만 자동 전송이 돌므로, 종전 방식(전송 버튼 탐색·클릭)을
                // 유지하되 확인을 건너뛰었다는 사실을 로그에 남긴다.
                Log.w(TAG, "자동 전송 (시도 $attempt): 입력란 노드가 없어 텍스트 확인 없이 진행 (삽입 시 확인으로 갈음)")
            }

            // IME 전송 액션 1순위 (v0.2.23): 전사문이 확인된 입력란이 있으면
            // 전송 버튼을 찾기 전에 그 입력란의 편집기 액션(ACTION_IME_ENTER —
            // 채팅 앱에서는 대개 '전송'으로 배정됨)을 먼저 수행한다. 버튼
            // 라벨 노출 타이밍에 기대지 않는 경로라, 라벨 레이스 자체를
            // 우회한다. 성공 판정은 버튼 경로와 동일하게 "입력란이
            // 비워졌는가"(텍스트 비노출형은 전송 버튼 소멸 여부)로 하며,
            // 액션이 거부되거나 비워지지 않으면 버튼 경로로 폴백한다.
            // ACTION_IME_ENTER는 API 30+ 전용이라 미만에서는 건너뛴다.
            var imeAttempted = imeTried
            if (!imeTried && probe.verified &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            ) {
                val imeTarget = findImeTargetNode(rootNode, sentText, probe.viaSpot)
                if (imeTarget != null) {
                    imeAttempted = true
                    val acted = try {
                        imeTarget.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "자동 전송 (시도 $attempt): IME 전송 액션 중 예외", e)
                        false
                    }
                    imeTarget.recycle()
                    if (acted) {
                        Log.i(TAG, "자동 전송 (시도 $attempt): IME 전송 액션 수행 — 비워짐 확인 대기")
                        val spotMode = probe.viaSpot
                        rootNode.recycle()
                        Handler(Looper.getMainLooper()).postDelayed({
                            val sent = if (spotMode) {
                                !isSendButtonStillActive(editableBounds)
                            } else {
                                isComposerCleared(sentText)
                            }
                            if (sent) {
                                Log.i(TAG, "자동 전송 확인됨 (시도 $attempt, IME 액션)")
                                vibrateOnce()
                                showToast(uiString(R.string.toast_sent))
                            } else {
                                Log.w(TAG, "자동 전송 (시도 $attempt): IME 액션 후에도 입력란이 비워지지 않음 — 전송 버튼 경로로 폴백")
                                tryAutoSend(sentText, attempt, imeTried = true, gestureRetried = gestureRetried)
                            }
                        }, AUTO_SEND_VERIFY_DELAY_MS)
                        return
                    }
                    Log.w(TAG, "자동 전송 (시도 $attempt): IME 전송 액션이 거부됨 — 전송 버튼 경로로 폴백")
                }
            }

            val candidate = findSendButton(rootNode, editableBounds)
            rootNode.recycle()
            // 라벨 대기 (v0.2.23): 라벨로 확정된 전송 버튼이 아직 없으면 —
            // 후보 자체가 없거나, 라벨 없는 아이콘 추정만 잡힌 경우 — 곧바로
            // 진행·실패하지 않고 잠시 뒤 새 트리로 다시 찾는다. 전송 버튼
            // 라벨은 대상 앱이 삽입을 반영한 뒤에야 접근성 트리에 노출되는
            // 일이 있어(2026-11-22 로그 분석), 첫 스캔의 무라벨은 버튼이
            // 없다는 뜻이 아니다. 대기 창이 끝나면 종전 경로를 그대로 탄다.
            if ((candidate == null || !lastSendButtonLabelMatched) &&
                labelRound < AUTO_SEND_LABEL_WAIT_MAX_ROUNDS
            ) {
                candidate?.recycle()
                Log.i(
                    TAG,
                    "자동 전송 (시도 $attempt): 전송 라벨 미노출 — 라벨 대기 재탐색 " +
                        "${labelRound + 1}/$AUTO_SEND_LABEL_WAIT_MAX_ROUNDS"
                )
                Handler(Looper.getMainLooper()).postDelayed({
                    tryAutoSend(sentText, attempt, 0, labelRound + 1, imeAttempted, gestureRetried)
                }, AUTO_SEND_LABEL_WAIT_INTERVAL_MS)
                return
            }
            if (candidate == null) {
                Log.w(TAG, "자동 전송 실패 (시도 $attempt): 전송 버튼 후보를 찾지 못함")
                onAutoSendFailed(attempt, sentText, "no_button")
                return
            }
            val candidateBounds = Rect()
            candidate.getBoundsInScreen(candidateBounds)
            // v0.2.17: 이 후보가 전송 라벨로 확정된 것인지 기억해 둔다 —
            // 좌표 탭은 라벨이 확인된 버튼에만 허용한다 (아래 폴백 참조).
            val foundLabelMatched = lastSendButtonLabelMatched
            var clicked = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!clicked) {
                // 버튼 노드 자체가 clickable=false인 앱(뮤즈 앱 실측)에서는
                // 클릭을 받는 조상이 실제 핸들러다 — 조상을 최대 3단계까지
                // 올라가며 클릭을 시도한다 (v0.2.14).
                var ancestor = candidate.parent
                var hops = 0
                while (!clicked && ancestor != null && hops < 3) {
                    if (ancestor.isClickable) {
                        clicked = ancestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        if (clicked) {
                            Log.i(TAG, "자동 전송 (시도 $attempt): 전송 버튼의 클릭 가능 조상 노드로 클릭 성공")
                        }
                    }
                    val next = ancestor.parent
                    ancestor.recycle()
                    ancestor = next
                    hops++
                }
                while (ancestor != null) {
                    val next = ancestor.parent
                    ancestor.recycle()
                    ancestor = next
                }
            }
            candidate.recycle()
            if (!clicked) {
                // 그래도 안 되면 실제 버튼 노드의 중심을 좌표 탭한다
                // (v0.2.13 폴백, v0.2.14에서 탭 대상을 버튼 자체로 정정 —
                // 종전에는 후보 노드의 중심이라 버튼과 어긋날 수 있었다).
                // v0.2.17 라벨 게이트: 좌표 탭은 눈먼 클릭이다 — 그 자리의
                // 버튼 정체는 상태 따라 바뀐다. 2026-11-19 폴드8 실측에서
                // 발송 직후 같은 자리가 녹음 버튼으로 바뀐 상태로 클릭이
                // 들어가 뮤즈 앱 자체 녹음이 켜지는 일이 있었다. 그래서
                // (1) 라벨로 확정된 버튼이 아니면 좌표 탭을 하지 않고,
                // (2) 탭 직전에 트리를 새로 읽어 같은 자리에 전송 라벨
                // 버튼이 그대로 있는지 재확인한 경우에만 탭한다.
                if (!foundLabelMatched) {
                    Log.w(TAG, "자동 전송 실패 (시도 $attempt): 라벨 없는 아이콘 후보라 좌표 탭을 하지 않음 (눈먼 탭 방지)")
                    onAutoSendFailed(attempt, sentText, "unlabeled_no_tap")
                    return
                }
                val freshRoot = rootInActiveWindow
                val freshCandidate = freshRoot?.let { findSendButton(it, editableBounds) }
                freshRoot?.recycle()
                val freshBounds = lastSendButtonBounds
                val freshOk = freshCandidate != null && lastSendButtonLabelMatched &&
                    freshBounds != null &&
                    kotlin.math.abs(freshBounds.centerX() - candidateBounds.centerX()) <= 24 &&
                    kotlin.math.abs(freshBounds.centerY() - candidateBounds.centerY()) <= 24
                freshCandidate?.recycle()
                if (!freshOk || freshBounds == null) {
                    Log.w(TAG, "자동 전송 실패 (시도 $attempt): 탭 직전 재확인에서 전송 버튼이 달라져 있어 탭을 중단함")
                    onAutoSendFailed(attempt, sentText, "tap_aborted")
                    return
                }
                Log.w(TAG, "자동 전송 (시도 $attempt): 전송 버튼 노드 클릭 거부 — 좌표 탭으로 폴백 (bounds=$freshBounds)")
                clicked = tapAt(
                    freshBounds.centerX().toFloat(),
                    freshBounds.centerY().toFloat()
                )
                if (!clicked) {
                    Log.w(TAG, "자동 전송 실패 (시도 $attempt): 좌표 탭도 접수되지 않음")
                    onAutoSendFailed(attempt, sentText, "click_false")
                    return
                }
            }
            val spotMode = probe.viaSpot
            Handler(Looper.getMainLooper()).postDelayed({
                // 텍스트 비노출형(위치 판정)에서는 입력란 텍스트로 비워짐을
                // 확인할 수 없어, 전송 버튼이 여전히 활성인지로 판정한다.
                val sent = if (spotMode) {
                    !isSendButtonStillActive(editableBounds)
                } else {
                    isComposerCleared(sentText)
                }
                if (sent) {
                    Log.i(TAG, "자동 전송 확인됨 (시도 $attempt)")
                    vibrateOnce()
                    showToast(uiString(R.string.toast_sent))
                } else if (!gestureRetried) {
                    // v0.2.25: 클릭·짧은 탭이 접수됐는데도 안 비워진 경우 —
                    // 곧바로 실패로 끝내지 않고, 실제 터치에 가까운 지속
                    // 시간의 제스처 탭으로 한 번 더 눌러 본다.
                    Log.w(TAG, "자동 전송 (시도 $attempt): 클릭 후에도 입력란에 전사문이 남아 있음 — 긴 제스처 탭으로 재시도")
                    retrySendWithLongGesture(
                        sentText, attempt, editableBounds, spotMode, candidateBounds
                    )
                } else {
                    Log.w(TAG, "자동 전송 실패 (시도 $attempt): 클릭 후에도 입력란에 전사문이 남아 있음")
                    onAutoSendFailed(attempt, sentText, "not_cleared")
                }
            }, AUTO_SEND_VERIFY_DELAY_MS)
        } catch (e: Exception) {
            Log.e(TAG, "자동 전송 중 예외 (시도 $attempt)", e)
        }
    }

    /**
     * 긴 제스처 탭 재시도 (v0.2.25): 노드 클릭·짧은 좌표 탭(60ms)까지
     * 접수됐는데 확인 단계에서 "안 비워짐"이 된 경우의 마지막 폴백.
     * 2026-11-23 긴 전사 실사용 실패가 이 형태였다 — 버튼은 찾았고 눌렀다는
     * 접수까지 됐지만 대상 앱 입력란이 반응하지 않았다. 짧은 합성 탭과
     * 질적으로 다른, 실제 손가락 터치에 가까운 지속 시간
     * ([LONG_GESTURE_TAP_DURATION_MS])의 스트로크를 dispatchGesture로
     * 보내 눌러 본다.
     *
     * 안전장치는 좌표 탭 폴백과 같은 원리다:
     * - 이 재시도 자체가 "아직 안 보내짐"이 확인된 뒤에만 나간다 — 발송이
     *   끝난 자리에 한 번 더 누르는 일이 없다.
     * - 탭 직전에 트리를 새로 읽어 전송 버튼을 다시 확정한다: 라벨로
     *   매칭되고, 직전에 눌렀던 버튼([expectedBounds])과 같은 자리(24px
     *   이내)일 때만 탭한다. 다르면 중단하고 종전대로 not_cleared 실패로
     *   넘긴다.
     * 탭 후 확인은 본 경로와 같은 방식·간격으로 한 번 더 하고, 그래도
     * 안 비워지면 not_cleared로 실패 처리한다.
     */
    private fun retrySendWithLongGesture(
        sentText: String,
        attempt: Int,
        editableBounds: Rect,
        spotMode: Boolean,
        expectedBounds: Rect
    ) {
        val freshRoot = rootInActiveWindow
        val freshCandidate = freshRoot?.let { findSendButton(it, editableBounds) }
        freshRoot?.recycle()
        val freshBounds = lastSendButtonBounds
        val freshOk = freshCandidate != null && lastSendButtonLabelMatched &&
            freshBounds != null &&
            kotlin.math.abs(freshBounds.centerX() - expectedBounds.centerX()) <= 24 &&
            kotlin.math.abs(freshBounds.centerY() - expectedBounds.centerY()) <= 24
        freshCandidate?.recycle()
        if (!freshOk || freshBounds == null) {
            Log.w(TAG, "자동 전송 실패 (시도 $attempt): 긴 제스처 탭 직전 재확인에서 전송 버튼이 달라져 있어 재시도를 중단함")
            onAutoSendFailed(attempt, sentText, "not_cleared")
            return
        }
        Log.i(TAG, "자동 전송 (시도 $attempt): 긴 제스처 탭 수행 (bounds=$freshBounds, duration=${LONG_GESTURE_TAP_DURATION_MS}ms)")
        val tapped = tapAt(
            freshBounds.centerX().toFloat(),
            freshBounds.centerY().toFloat(),
            LONG_GESTURE_TAP_DURATION_MS
        )
        if (!tapped) {
            Log.w(TAG, "자동 전송 실패 (시도 $attempt): 긴 제스처 탭도 접수되지 않음")
            onAutoSendFailed(attempt, sentText, "not_cleared")
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            // 판정 방식은 본 경로 확인과 동일하다 (텍스트형은 비워짐,
            // 위치 판정형은 전송 버튼 활성 여부).
            val sent = if (spotMode) {
                !isSendButtonStillActive(editableBounds)
            } else {
                isComposerCleared(sentText)
            }
            if (sent) {
                Log.i(TAG, "자동 전송 확인됨 (시도 $attempt, 긴 제스처 탭)")
                vibrateOnce()
                showToast(uiString(R.string.toast_sent))
            } else {
                Log.w(TAG, "자동 전송 실패 (시도 $attempt): 긴 제스처 탭 후에도 입력란에 전사문이 남아 있음")
                onAutoSendFailed(attempt, sentText, "not_cleared")
            }
        }, AUTO_SEND_VERIFY_DELAY_MS)
    }

    /**
     * 자동 전송이 한 번 실패했을 때: 1회만 재시도하고, 최종 실패면 안내한다.
     * [reason]은 실패 지점 코드 — 재시도·최종 실패 로그와 최종 안내 문구를
     * 가르는 데 쓴다. 전사문이 입력란에서 확인되지 않은 경우(text_absent)의
     * 최종 안내는 "입력돼 있다"고 말하지 않는다 (사실과 달라지기 때문).
     */
    private fun onAutoSendFailed(attempt: Int, sentText: String, reason: String) {
        if (attempt < 2) {
            Log.w(TAG, "자동 전송 재시도 예정 (시도 $attempt 실패, 이유=$reason)")
            Handler(Looper.getMainLooper()).postDelayed({
                tryAutoSend(sentText, attempt + 1)
            }, AUTO_SEND_RETRY_DELAY_MS)
        } else {
            Log.w(TAG, "자동 전송 최종 실패 (이유=$reason)")
            if (reason == "text_absent") {
                showToastLong(uiString(R.string.toast_autosend_failed))
            } else {
                showToastLong(uiString(R.string.toast_send_button_not_found))
            }
        }
    }

    /** 전사문 보유 입력란 탐지 결과 (probeEditables). */
    private class EditableProbe(
        /** 전사문을 품은 입력란이 확인됐는지. */
        val verified: Boolean,
        /** 편집 가능한 노드가 트리에 하나라도 있었는지. */
        val anyEditable: Boolean,
        /** 전사문을 품은 입력란의 경계 — 전송 버튼 점수 매기기의 기준점. 없으면 빈 경계. */
        val bounds: Rect,
        /** 탐지된 입력란들의 관측 기록(클래스·길이·미리보기) — 실패 시 근거 로깅용. */
        val sightings: List<String> = emptyList(),
        /** 삽입 대상 위치 판정(텍스트 비노출형)으로 확인된 경우인지. */
        val viaSpot: Boolean = false,
    )

    /**
     * 텍스트 비교용 정규화: 모든 공백(줄바꿈·연속 공백 포함)을 한 칸으로
     * 접고 앞뒤를 다듬는다. 대상 앱이 붙여넣은 문장을 자기 식으로
     * 다시 감싸거나(줄바꿈 삽입 등) 공백을 바꾸면 원문 그대로의 contains가
     * 어긋나는데, 삽입 확인(노드 refresh 직독)은 되고 자동 전송 probe
     * (새 트리)만 text_absent로 실패한 2026-11-19 실측이 그 형태였다.
     */
    private fun normalizeForMatch(s: String): String =
        s.replace(Regex("\\s+"), " ").trim()

    /**
     * 창 트리에서 [sentText]를 실제로 품은 편집 가능 노드를 찾는다.
     * 포커스 입력 노드를 먼저 보고, 거기 없으면 트리 전체(상한 1000노드)를
     * 훑는다 — 입력란이 여럿인 화면에서 트리 순서상 첫 번째 입력란만 읽으면
     * 엉뚱한 칸을 보고 전사문이 없다고 오판할 수 있기 때문이다.
     * 뮤즈 앱처럼 입력칸 노드가 아예 잡히지 않는 경우까지 결과로 구분해
     * 돌려준다 (verified=false, anyEditable=false).
     */
    private fun probeEditables(root: AccessibilityNodeInfo, sentText: String): EditableProbe {
        var anyEditable = false
        val sightings = mutableListOf<String>()
        val sentNorm = normalizeForMatch(sentText)
        // 삽입 대상 위치 판정 (v0.2.11): 이번 전사문을 삽입 확인한 입력란과
        // 같은 패키지·같은 전사문일 때만 유효하다. 대상 앱이 입력란 텍스트를
        // 접근성 트리에 노출하지 않는 형태(실측: EditText len=0인데 화면에는
        // 전사문이 들어 있음)에서는, 텍스트가 비어 보이는 그 칸이 삽입
        // 대상과 같은 위치면 그 칸이 대상이라고 판정한다. 다른(비어 있지
        // 않은) 텍스트를 품은 칸은 위치가 같아도 대상으로 인정하지 않는다.
        val remembered = lastInsertBounds
        val rememberValid = remembered != null &&
            lastInsertPackage != null &&
            lastInsertPackage == root.packageName?.toString() &&
            lastInsertText != null &&
            normalizeForMatch(lastInsertText!!) == sentNorm
        fun isRememberedSpot(node: AccessibilityNodeInfo, nodeText: String): Boolean {
            if (!rememberValid || remembered == null) return false
            if (nodeText.isNotEmpty()) return false
            val b = Rect()
            node.getBoundsInScreen(b)
            return kotlin.math.abs(b.centerX() - remembered.centerX()) <= 12 &&
                kotlin.math.abs(b.centerY() - remembered.centerY()) <= 12 &&
                kotlin.math.abs(b.width() - remembered.width()) <= 24 &&
                kotlin.math.abs(b.height() - remembered.height()) <= 24
        }
        fun sightingOf(node: AccessibilityNodeInfo, text: String) {
            if (sightings.size >= 6) return
            val cls = node.className?.toString()?.substringAfterLast('.') ?: "?"
            sightings.add("$cls len=${text.length} \"${text.take(16)}\"")
        }
        // 1) 포커스 입력 노드 — 대개는 여기가 방금 삽입된 입력칸이다.
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.isEditable }
        if (focused != null) {
            anyEditable = true
            val text = focused.text?.toString() ?: ""
            sightingOf(focused, text)
            val bounds = Rect()
            focused.getBoundsInScreen(bounds)
            val hit = normalizeForMatch(text).contains(sentNorm)
            val spotHit = !hit && isRememberedSpot(focused, text)
            focused.recycle()
            if (spotHit) {
                Log.i(TAG, "자동 전송 탐지: 삽입 대상과 같은 위치의 입력란 확인 (텍스트 비노출형)")
                return EditableProbe(true, true, bounds, sightings, viaSpot = true)
            }
            if (hit) return EditableProbe(true, true, bounds, sightings)
        }
        // 2) 트리 전체에서 전사문을 품은 편집 가능 노드를 찾는다.
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val seen = mutableListOf<AccessibilityNodeInfo>()
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { queue.add(it); seen.add(it) }
        }
        var visited = 0
        var hitBounds: Rect? = null
        var spotHitInTree = false
        while (queue.isNotEmpty() && visited < 1000) {
            val node = queue.removeFirst()
            visited++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it); seen.add(it) }
            }
            if (!node.isEditable) continue
            anyEditable = true
            val text = node.text?.toString() ?: ""
            sightingOf(node, text)
            if (hitBounds == null && normalizeForMatch(text).contains(sentNorm)) {
                hitBounds = Rect()
                node.getBoundsInScreen(hitBounds)
            } else if (hitBounds == null && isRememberedSpot(node, text)) {
                Log.i(TAG, "자동 전송 탐지: 삽입 대상과 같은 위치의 입력란 확인 (텍스트 비노출형)")
                hitBounds = Rect()
                node.getBoundsInScreen(hitBounds)
                spotHitInTree = true
            }
        }
        for (node in seen) node.recycle()
        return if (hitBounds != null) {
            EditableProbe(true, true, hitBounds, sightings, viaSpot = spotHitInTree)
        } else {
            EditableProbe(false, anyEditable, Rect(), sightings)
        }
    }

    /**
     * IME 전송 액션(ACTION_IME_ENTER)을 수행할 입력란 노드를 찾는다 (v0.2.23).
     * probeEditables와 같은 기준으로 — 포커스 입력 노드 우선, 없으면 트리
     * 전체에서 전사문을 품은 편집 가능 노드 — 찾되, 노드 자체가 필요해
     * probe와 별도로 탐색한다. 텍스트 비노출형(viaSpot)이면 삽입 때 기억한
     * 위치와 일치하는 빈 입력란을 대상으로 삼는다. 반환된 노드는 호출자가
     * recycle한다.
     */
    private fun findImeTargetNode(
        root: AccessibilityNodeInfo,
        sentText: String,
        viaSpot: Boolean
    ): AccessibilityNodeInfo? {
        val sentNorm = normalizeForMatch(sentText)
        fun matches(node: AccessibilityNodeInfo): Boolean {
            val text = node.text?.toString() ?: ""
            if (normalizeForMatch(text).contains(sentNorm)) return true
            if (viaSpot && text.isEmpty()) {
                val remembered = lastInsertBounds ?: return false
                val b = Rect()
                node.getBoundsInScreen(b)
                return kotlin.math.abs(b.centerX() - remembered.centerX()) <= 12 &&
                    kotlin.math.abs(b.centerY() - remembered.centerY()) <= 12
            }
            return false
        }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.isEditable }
        if (focused != null) {
            if (matches(focused)) return focused
            focused.recycle()
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val seen = mutableListOf<AccessibilityNodeInfo>()
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { queue.add(it); seen.add(it) }
        }
        var visited = 0
        var hit: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty() && visited < 1000) {
            val node = queue.removeFirst()
            visited++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it); seen.add(it) }
            }
            if (hit == null && node.isEditable && matches(node)) {
                hit = node
            }
        }
        for (node in seen) {
            if (node !== hit) node.recycle()
        }
        return hit
    }

    /**
     * 창 트리에서 전송 버튼 후보를 찾는다(상한 1000노드). 반환된 노드는 호출자가 recycle한다.
     * 점수: 전송 라벨 100점, 제출 라벨 50점, 입력칸 오른쪽·같은 행이면 각 +20점.
     * 라벨이 전혀 없으면 입력칸과 같은 행 오른쪽의 작은 아이콘 버튼만 10점으로 후보에 올린다.
     */
    private fun findSendButton(
        root: AccessibilityNodeInfo,
        editableBounds: Rect
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val seen = mutableListOf<AccessibilityNodeInfo>()
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { queue.add(it); seen.add(it) }
        }
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var visited = 0
        while (queue.isNotEmpty() && visited < 1000) {
            val node = queue.removeFirst()
            visited++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it); seen.add(it) }
            }
            // v0.2.14: isClickable을 후보 조건에서 뺐다. 뮤즈 앱의 실제 전송
            // 버튼은 clickable=false로 보고된다 (2026-11-19 양쪽 폰 로그에서
            // '건너뜀: clickable=false' 반복 확인) — 조건을 걸면 엉뚱한
            // 노드를 집어 그 중심을 탭하는 오작동이 났다. 클릭 가능 여부는
            // 클릭 단계에서 조상 탐색으로 해결한다.
            if (!node.isVisibleToUser || !node.isEnabled) {
                // 전송 라벨을 달고 있는데 비활성·비가시라 건너뛴 노드는 따로
                // 남긴다 — 자동 전송 간헐 실패의 흔한 원인(버튼 활성화 지연)을
                // 실기기 로그에서 no_button과 구분하기 위해서다 (v0.2.3).
                val skippedLabel = ((node.contentDescription ?: "").toString() + " " +
                    (node.text ?: "").toString()).lowercase()
                if (SEND_LABELS.any { skippedLabel.contains(it) }) {
                    Log.w(
                        TAG,
                        "전송 버튼 후보를 건너뜀: visible=${node.isVisibleToUser} " +
                            "enabled=${node.isEnabled} clickable=${node.isClickable}"
                    )
                }
                continue
            }
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.isEmpty) continue
            // v0.2.15 게이트: 전송 버튼은 입력란과 같은 행에 있고 버튼다운
            // 크기여야 한다. 2026-11-19 폴드6 실측에서 화면 상단의 큰
            // TextView(146,0-884,287 — 라벨만 우연히 일치)가 버튼으로
            // 확정돼 엉뚱한 곳을 탭하고도 '확인됨'으로 오판한 사례.
            // 같은 행이 아니면 라벨이 맞아도 후보에서 제외한다 — 버튼이
            // 아직 안 나타난 경우면 no_button으로 재시도를 타는 편이
            // 오작동보다 낫다.
            val rowHeight = editableBounds.height().coerceAtLeast(1)
            val sameRow = abs(bounds.centerY() - editableBounds.centerY()) <= rowHeight
            if (!sameRow) continue
            if (bounds.width() > 360 || bounds.height() > 360) continue
            val label = ((node.contentDescription ?: "").toString() + " " +
                (node.text ?: "").toString()).lowercase()
            var score = when {
                SEND_LABELS.any { label.contains(it) } -> 100
                label.contains("제출") || label.contains("submit") -> 50
                else -> 0
            }
            if (score >= 50) {
                Log.i(
                    TAG,
                    "전송 라벨 노드: class=${node.className} label='${label.take(40)}' " +
                        "clickable=${node.isClickable} bounds=$bounds"
                )
            }
            if (score == 0) {
                // 라벨 없는 아이콘 버튼: 입력칸과 같은 행, 오른쪽 절반 너머, 작은 크기만 후보.
                val rightSide = bounds.left >= editableBounds.left + editableBounds.width() / 2
                val small = bounds.width() <= 280 && bounds.height() <= 280
                if (!(sameRow && rightSide && small)) continue
                score = 10
            } else {
                if (bounds.centerX() > editableBounds.centerX()) score += 20
                if (sameRow) score += 20
            }
            if (score > bestScore) {
                bestScore = score
                best = node
            }
        }
        // 확정된 버튼 노드 자체의 bounds를 기억한다 — 좌표 탭 폴백은
        // 클릭 대상 노드가 아니라 실제 버튼의 중심을 탭해야 한다 (v0.2.14).
        lastSendButtonBounds = best?.let { node ->
            Rect().also { node.getBoundsInScreen(it) }
        }
        // v0.2.17: 확정 근거도 함께 기억한다. 전송 라벨로 매칭된 후보인지,
        // 아니면 라벨 없는 아이콘 추정(점수 10)으로 잡힌 후보인지에 따라
        // 좌표 탭 허용 여부와 발송 확인 판정이 달라진다.
        lastSendButtonLabelMatched = best != null && bestScore >= 50
        if (best != null) {
            Log.i(
                TAG,
                "전송 버튼 확정: class=${best.className} clickable=${best.isClickable} " +
                    "bounds=$lastSendButtonBounds"
            )
        }
        for (node in seen) {
            if (node !== best) node.recycle()
        }
        return best
    }

    /** findSendButton이 확정한 전송 버튼 노드 자체의 화면 bounds (좌표 탭 폴백용). */
    private var lastSendButtonBounds: Rect? = null

    /** 마지막 findSendButton의 확정 후보가 전송 라벨로 매칭된 것인지 (아이콘 추정이면 false). */
    private var lastSendButtonLabelMatched: Boolean = false

    /**
     * 좌표 탭 (v0.2.13): 노드 클릭이 거부될 때 그 좌표를 직접 탭한다.
     * v0.2.16: 결과 콜백으로 완료/취소를 로그에 남긴다 — 접수(true)와
     * 실제 전달(완료)은 다르며, 취소되는데도 성공으로 착각한 전력이 있다.
     * 접근성 설정 XML의 canPerformGestures 선언도 함께 추가했다 —
     * 선언이 없으면 제스처 전달 자체가 보장되지 않는다.
     * v0.2.25: 스트로크 지속 시간을 [durationMs]로 받는다 — 기본값은 종전의
     * 짧은 합성 탭([TAP_DURATION_MS])이고, 긴 제스처 탭 재시도
     * ([retrySendWithLongGesture])는 실제 터치에 가까운
     * [LONG_GESTURE_TAP_DURATION_MS]를 넘긴다. 로그에 지속 시간을 함께
     * 남겨 실기기 로그에서 두 탭을 구분할 수 있게 한다.
     */
    private fun tapAt(x: Float, y: Float, durationMs: Long = TAP_DURATION_MS): Boolean {
        return try {
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    Log.i(TAG, "좌표 탭 전달 완료 ($x, $y, ${durationMs}ms)")
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w(TAG, "좌표 탭이 취소됨 ($x, $y, ${durationMs}ms)")
                }
            }
            val accepted = dispatchGesture(gesture, callback, null)
            Log.i(TAG, "좌표 탭 접수: $accepted ($x, $y, ${durationMs}ms)")
            accepted
        } catch (e: Exception) {
            Log.w(TAG, "좌표 탭 실패", e)
            false
        }
    }

    /**
     * 방금 클릭한 전송 버튼이 같은 자리에 활성 상태로 여전히 있는지.
     * 텍스트 비노출형 입력란에서는 발송 후 입력란이 비워진 것을 텍스트로
     * 확인할 수 없어, 전송이 나가면 버튼이 비활성화·소멸·변형되는 것으로
     * 갈음한다 (v0.2.15에서 findSendButton과 같은 후보 규칙으로 재작성 —
     * 종전의 라벨 전용 탐색은 아이콘형 버튼을 못 봐서 미발송을 발송으로
     * 오판했다).
     */
    private fun isSendButtonStillActive(editableBounds: Rect): Boolean {
        val clickedBounds = lastSendButtonBounds ?: return false
        val rootNode = rootInActiveWindow ?: return false
        val candidate = findSendButton(rootNode, editableBounds)
        rootNode.recycle()
        if (candidate == null) return false
        val b = Rect()
        candidate.getBoundsInScreen(b)
        // v0.2.17: 전송 라벨로 매칭된 후보만 '버튼이 남아 있음'의 증거로
        // 삼는다. 발송이 끝나면 뮤즈 앱은 그 자리의 버튼이 녹음 버튼으로
        // 바뀌는데, 라벨 없는 아이콘 추정만으로 잡으면 그 녹음 버튼을
        // 전송 버튼으로 오인해 '발송됐는데 실패'로 거짓 판정한다
        // (2026-11-19 폴드8 실측 — 실제로는 탭 한 번에 발송 완료).
        // findSendButton을 방금 호출했으므로 lastSendButtonLabelMatched는
        // 이 확인 시점 후보의 매칭 여부를 담고 있다.
        val stillThere = candidate.isEnabled && lastSendButtonLabelMatched &&
            kotlin.math.abs(b.centerX() - clickedBounds.centerX()) <= 16 &&
            kotlin.math.abs(b.centerY() - clickedBounds.centerY()) <= 16
        candidate.recycle()
        return stillThere
    }

    /** 전송 확인: 입력칸이 사라졌거나 전사문이 더 이상 없으면 발송된 것으로 본다. */
    private fun isComposerCleared(sentText: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        var editable = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.isEditable }
        if (editable == null) editable = findEditableNode(rootNode)
        if (editable == null) {
            rootNode.recycle()
            return true
        }
        val nowText = editable.text?.toString() ?: ""
        editable.recycle()
        rootNode.recycle()
        return !normalizeForMatch(nowText).contains(normalizeForMatch(sentText))
    }

    /**
     * 노드 하나를 대상으로 붙여넣기 → 직접 설정 순으로 삽입을 시도하고 실제 반영 여부로 판정한다.
     * 어느 경로로 삽입됐는지를 로그로 남긴다 (v0.2.3) — 자동 전송이 번갈아
     * 성공/실패한다는 보고가 있어, 삽입 경로(PASTE/SET_TEXT)와 전송 성패의
     * 상관을 실기기 로그로 판정하기 위해서다.
     */
    private fun tryInsertIntoNode(node: AccessibilityNodeInfo, text: String): Boolean {
        val beforeText = node.text?.toString() ?: ""
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            node.refresh()
            val afterText = node.text?.toString() ?: ""
            if (afterText != beforeText &&
                (afterText.contains(text) || afterText.length >= beforeText.length + text.length - 2)
            ) {
                Log.i(TAG, "삽입 경로: PASTE (반영 확인됨)")
                return true
            }
            Log.w(TAG, "삽입 경로: PASTE가 반환됐으나 반영이 확인되지 않음 — SET_TEXT로 폴백")
        }
        if (beforeText.length <= SET_TEXT_MAX_LENGTH) {
            val ok = setTextMerged(node, beforeText, text)
            Log.i(TAG, "삽입 경로: SET_TEXT (성공=$ok)")
            return ok
        }
        Log.w(TAG, "삽입 실패: PASTE 불가 + 기존 텍스트가 길어 SET_TEXT도 건너뜀")
        return false
    }

    /** 창 트리를 너비 우선으로 탐색해 첫 번째 편집 가능 노드를 찾는다(상한 200노드). 반환된 노드는 호출자가 recycle한다. */
    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        var visited = 0
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { queue.add(it) }
        }
        while (queue.isNotEmpty() && visited < 200) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable) {
                while (queue.isNotEmpty()) queue.removeFirst().recycle()
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
            node.recycle()
        }
        while (queue.isNotEmpty()) queue.removeFirst().recycle()
        return null
    }

    /** 현재 선택 영역 위치에 [insert]를 끼워 넣은 전체 문자열을 ACTION_SET_TEXT로 설정하고 반영 여부를 확인한다. */
    private fun setTextMerged(node: AccessibilityNodeInfo, beforeText: String, insert: String): Boolean {
        val selStart = node.textSelectionStart
        val selEnd = node.textSelectionEnd
        val merged = if (selStart in 0..beforeText.length && selEnd in selStart..beforeText.length) {
            beforeText.substring(0, selStart) + insert + beforeText.substring(selEnd)
        } else {
            beforeText + insert
        }
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        node.refresh()
        val afterText = node.text?.toString() ?: ""
        return afterText.contains(insert)
    }

    private fun vibrateOnce() {
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            // minSdk 26이라 VibrationEffect를 항상 쓸 수 있다.
            vibrator.vibrate(
                VibrationEffect.createOneShot(VIBRATION_DURATION_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } catch (e: Exception) {
            Log.w(TAG, "햅틱 실패", e)
        }
    }

    /** 시작 탭 접수 확인용 짧은 햅틱 (v0.2.22) — [vibrateOnce]의 시작 신호와 구분된다. */
    private fun vibrateTapAck() {
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            vibrator.vibrate(
                VibrationEffect.createOneShot(
                    TAP_ACK_VIBRATION_DURATION_MS, VibrationEffect.DEFAULT_AMPLITUDE
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "탭 접수 햅틱 실패", e)
        }
    }

    private fun showToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showToastLong(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // 창 구성이 바뀌면(키보드 표시/숨김 포함) 포커스 필드를
                // 다시 읽는다 (v0.2.26). v0.9.4 (보드 82행 IME 상승 2단계 이동 회귀 수정):
                // 키보드가 올라오는 동안에는 중간 content/click 재평가가 먼저 실행돼
                // 절반쯤 올라간 위치로 1차 이동한 뒤 종료 후 2차 보정이 보였다.
                // 전환이 감지되면 선행 content/click 예약을 취소하고, 키보드 상승 중에는
                // 애니메이션 완료(약 250~350ms)를 덮는 IME_RISE_SETTLE_DEBOUNCE_MS로
                // 미뤄 최종 위치로 한 번만 이동하게 합친다. 키보드 하강은 기존 150ms 유지.
                val nowKbTop = currentKeyboardTop()
                val prevKbTop = lastObservedKeyboardTop
                val isImeRising =
                    (prevKbTop == null && nowKbTop != null) ||
                        (prevKbTop != null && nowKbTop != null && nowKbTop < prevKbTop)
                val isImeDropping =
                    (prevKbTop != null && nowKbTop == null) ||
                        (prevKbTop != null && nowKbTop != null && nowKbTop > prevKbTop)
                lastObservedKeyboardTop = nowKbTop
                lastReevalTriggerSource = when {
                    isImeRising -> "win_ime_rise"
                    isImeDropping -> "win_ime_drop"
                    else -> "win_change"
                }
                val debounceMs = if (isImeRising) {
                    IME_RISE_SETTLE_DEBOUNCE_MS
                } else {
                    WINDOWS_CHANGED_DEBOUNCE_MS
                }
                idleHandler.removeCallbacks(contentReevalRunnable)
                idleHandler.removeCallbacks(clickReevalRunnable)
                idleHandler.removeCallbacks(windowsChangedReevalRunnable)
                // v0.9.8: 후속 TYPE_WINDOWS_CHANGED(prevKbTop=null, nowKbTop=null)에서
                // 진행 중인 하강 정착 예약을 지우지 않도록 shouldCancelImeDropSettle()로 가드.
                if (AnchorMath.shouldCancelImeDropSettle(isImeRising, isImeDropping)) {
                    idleHandler.removeCallbacks(imeDropSettleRunnable1)
                    idleHandler.removeCallbacks(imeDropSettleRunnable2)
                }
                windowsReevalPending = true
                idleHandler.postDelayed(windowsChangedReevalRunnable, debounceMs)
                if (isImeDropping) {
                    idleHandler.postDelayed(imeDropSettleRunnable1, IME_DROP_SETTLE_DEBOUNCE_MS)
                    idleHandler.postDelayed(imeDropSettleRunnable2, IME_DROP_SETTLE_FINAL_MS)
                }
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                // 새로 포커스된 노드가 편집 가능 필드가 아니면 포커스가
                // 입력창을 떠난 것으로 보고 상태 기계에 직접 알린다
                // (v0.2.27). 같은 창 안에서 포커스만 옮겨 가는 경우
                // (폴드6+뮤즈 앱 실측)는 창 이벤트가 오지 않아 재평가
                // 경로만으로는 낡은 포커스를 놓친다. 이벤트 객체와
                // 소스 노드는 콜백이 끝나면 회수되므로 판정은 동기적으로
                // 하고, 소스가 없으면 종전 재평가 경로로 폴백한다.
                val source = event.source
                val focusedNonEditable = source != null && !source.isEditable
                source?.recycle()
                if (focusedNonEditable) {
                    idleHandler.post { notifyFocusLost() }
                } else {
                    idleHandler.post { refreshFocusedField() }
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // 포커스 유지 중 필드가 움직이는 경우(스크롤·레이아웃
                // 변화)를 잡는다 (v0.2.27). 창/키보드 전환 디바운스가
                // 이미 대기 중이면(v0.9.4) 조기 100ms 재평가로 중간 위치에
                // 점프하지 않도록 대기 중인 창 재평가로 합친다.
                if (windowsReevalPending) {
                    idleHandler.removeCallbacks(contentReevalRunnable)
                    return
                }
                idleHandler.removeCallbacks(contentReevalRunnable)
                idleHandler.postDelayed(
                    contentReevalRunnable, FOCUS_REEVAL_AFTER_CONTENT_MS
                )
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                // 입력창 밖을 탭한 경우를 잡기 위해, 짧은 지연 뒤 포커스를
                // 재평가한다 (v0.2.27). v0.9.4부터 추적 가능한 Runnable을 써서
                // 창/키보드 전환이 시작되면 취소·합병하고 onDestroy에서 정리한다.
                idleHandler.removeCallbacks(clickReevalRunnable)
                idleHandler.postDelayed(
                    clickReevalRunnable, FOCUS_REEVAL_AFTER_CLICK_MS
                )
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
                // 이벤트 객체는 콜백이 끝나면 회수되므로 동기 처리한다.
                handleTextChanged(event)
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        // 바인딩이 풀리면 실연결도 끝난 것이다 (v0.2.4) — 인스턴스를 비워
        // 권한 상태 표시와 자동 전송 전 확인이 '연결 끊김'으로 보게 한다.
        if (liveInstance === this) liveInstance = null
        return super.onUnbind(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 폴드 접힘/펼침, 화면 회전, 분할화면 크기 변경 시 구형 보정 캐시와
        // 레이아웃 키를 비우고 즉시 재앵커를 예약한다 (v0.9.1, 보드 82행).
        lastCorrectedSignature = null
        lastCorrectedY = null
        lastAppliedLayoutKey = null
        if (!overlayAttached || !::floatingView.isInitialized) return
        Log.i(
            TAG,
            "화면 구성 변경 감지: screen=${newConfig.screenWidthDp}x${newConfig.screenHeightDp}dp " +
                "orient=${newConfig.orientation} — 재앵커 예약"
        )
        focusedWindowBounds = null
        lastReevalTriggerSource = "config"
        idleHandler.removeCallbacks(contentReevalRunnable)
        idleHandler.removeCallbacks(clickReevalRunnable)
        idleHandler.removeCallbacks(windowsChangedReevalRunnable)
        idleHandler.removeCallbacks(imeDropSettleRunnable1)
        idleHandler.removeCallbacks(imeDropSettleRunnable2)
        windowsReevalPending = true
        idleHandler.postDelayed(windowsChangedReevalRunnable, WINDOWS_CHANGED_DEBOUNCE_MS)
    }

    override fun onDestroy() {
        if (liveInstance === this) liveInstance = null
        super.onDestroy()
        disarmPrepTimeout()
        focusLink.reset()
        idleHandler.removeCallbacks(windowsChangedReevalRunnable)
        idleHandler.removeCallbacks(imeDropSettleRunnable1)
        idleHandler.removeCallbacks(imeDropSettleRunnable2)
        idleHandler.removeCallbacks(contentReevalRunnable)
        idleHandler.removeCallbacks(clickReevalRunnable)
        windowsReevalPending = false
        idleHandler.removeCallbacks(longPressCancelRunnable)
        startCueTimeoutRunnable?.let { idleHandler.removeCallbacks(it) }
        startCueTimeoutRunnable = null
        releaseStartCuePlayer()
        releaseEndCuePlayer()
        if (::settingsStore.isInitialized) {
            try {
                settingsStore.unregisterChangeListener(prefsListener)
            } catch (e: Exception) {
                Log.w(TAG, "설정 리스너 해제 실패", e)
            }
        }
        if (recording) {
            audioRecorder.cancelRecording()
            BluetoothAudioRouter.release(this)
            recording = false
        }
        // 녹음 중이 아니어도 예열 세션이 남아 있을 수 있다 (v0.2.2).
        BluetoothAudioRouter.releaseWarm(this)
        // windowManager가 아직 준비되지 않은 상태에서 종료돼도 안전하게 가드한다.
        if (::floatingView.isInitialized && overlayAttached) {
            try {
                windowManager?.removeView(floatingView)
            } catch (e: Exception) {
                Log.w(TAG, "플로팅 뷰 제거 실패", e)
            }
            overlayAttached = false
        }
        windowManager = null
        scope.cancel()
    }

    companion object {
        /**
         * 지금 시스템에 실제로 연결돼 있는 서비스 인스턴스 (v0.2.4).
         * onServiceConnected에서 잡히고 onUnbind·onDestroy에서 비워진다.
         * 접근성 '설정 등록값'은 업데이트 뒤에도 켜진 채 남지만 실제
         * 바인딩은 죽어 있을 수 있어(좀비 상태), 실연결 판단은 이
         * 인스턴스로만 한다.
         */
        @Volatile
        var liveInstance: DictationAccessibilityService? = null
            private set

        /** 접근성 서비스가 설정값이 아니라 실제로 연결돼 동작 중인지. */
        fun isServiceAlive(): Boolean = liveInstance != null

        /**
         * 기록 탭의 '다시 전사' (v0.8): 서비스가 살아 있으면 실패 건을
         * 큐에 다시 넣고 true를 돌려준다. 서비스가 꺼져 있으면 false —
         * 호출자가 항목을 QUEUED로만 표시해 두면 서비스가 켜질 때
         * 시작 복구(recoverOnStartup)가 다시 처리한다.
         */
        fun requestRetry(entryId: Long): Boolean =
            liveInstance?.enqueueRetry(entryId) ?: false

        private const val TAG = "DictationService"
        private const val VIBRATION_DURATION_MS = 50L
        private const val CLIPBOARD_RESTORE_DELAY_MS = 500L

        /** ACTION_SET_TEXT 폴백을 허용하는 입력칸 최대 길이 — 긴 리치 문서는 서식 파괴 위험으로 제외. */
        private const val SET_TEXT_MAX_LENGTH = 2000

        /** 삽입 후 대상 앱이 전송 버튼을 활성화할 때까지 기다리는 시간. */
        private const val AUTO_SEND_FIRST_DELAY_MS = 700L

        /** 전송 클릭 뒤 입력칸이 비워졌는지 확인할 때까지의 시간. */
        private const val AUTO_SEND_VERIFY_DELAY_MS = 600L

        /** 자동 전송 재시도 간격 (재시도는 최대 1회). */
        private const val AUTO_SEND_RETRY_DELAY_MS = 600L

        /** 전사문 탐지 폴링 간격·최대 라운드 (v0.2.10) — 150ms × 10 = 최대 1.5초. */
        private const val AUTO_SEND_PROBE_INTERVAL_MS = 150L
        private const val AUTO_SEND_PROBE_MAX_ROUNDS = 10

        /** 전송 라벨 대기 재탐색 간격·최대 라운드 (v0.2.23) — 250ms × 10 = 최대 2.5초. 라벨 노출이 늦는 타이밍 레이스(2026-11-22 로그 분석) 대응. */
        private const val AUTO_SEND_LABEL_WAIT_INTERVAL_MS = 250L
        private const val AUTO_SEND_LABEL_WAIT_MAX_ROUNDS = 10

        /** 좌표 탭의 기본 스트로크 지속 시간 (v0.2.13~) — 짧은 합성 탭. */
        private const val TAP_DURATION_MS = 60L

        /**
         * 긴 제스처 탭의 스트로크 지속 시간 (v0.2.25) — 실제 손가락 터치에
         * 가까운 길이로 잡되, 길게 누르기 임계(보통 400ms 이상)보다는 짧게
         * 유지해 롱프레스로 오인되지 않게 한다.
         */
        private const val LONG_GESTURE_TAP_DURATION_MS = 200L

        /** 전송 버튼으로 인정하는 접근성 라벨들. */
        private val SEND_LABELS = listOf("보내기", "전송", "send")

        /**
         * 포커스 준비 타임아웃 (v0.2.26). 준비 게이트 자체의 설계 최악
         * 합계(라우팅 상한 + 통신 채널 안내 상한 ≈ 12초)보다 길게 잡아,
         * 정상 진행 중인 게이트를 끊지 않고 진짜 멈춤만 회수한다.
         */
        private const val PREP_TIMEOUT_MS = 15_000L

        /**
         * 클릭 이벤트 뒤 포커스를 재평가하기까지의 지연 (v0.2.27).
         * 탭으로 포커스가 옮겨 가는 중이므로, 새 포커스가 자리 잡은 뒤에
         * 읽히게 짧게 미룬다.
         */
        /** 홈 화면으로 판정해 아이콘을 숨기는 런처 패키지들 (v0.2.31). */
        private val LAUNCHER_PACKAGES = setOf(
            "com.sec.android.app.launcher",
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "com.miui.home",
            "com.huawei.android.launcher",
            "net.oneplus.launcher",
            "com.oppo.launcher"
        )

        private const val FOCUS_REEVAL_AFTER_CLICK_MS = 300L

        /** 창 내용 변경 뒤 포커스 재평가까지의 지연 (v0.2.27) — 연속 이벤트를 하나로 합치는 간격. */
        private const val FOCUS_REEVAL_AFTER_CONTENT_MS = 100L

        /**
         * 창 구성 변경(TYPE_WINDOWS_CHANGED 등) 뒤 포커스 재평가까지의
         * 디바운스 (v0.8.17, 설화씨 소스 검토 반영). 키보드 개폐·창
         * 전환 애니메이션이 끝나는 시간을 덮는 120~180ms 범위의
         * 중간값 — 전환 도중의 흔들리는 bounds로 앵커를 맞추지 않는다.
         */
        private const val WINDOWS_CHANGED_DEBOUNCE_MS = 150L

        /**
         * 키보드(IME) 상승 애니메이션 중 조기 이동·2단계 점프를 막기 위한
         * 정착 디바운스 (v0.9.4, 보드 82행). Fold6/One UI 기준 IME 상승
         * 애니메이션(~250~350ms)이 끝난 뒤 1회만 최종 위치로 이동시킨다.
         */
        private const val IME_RISE_SETTLE_DEBOUNCE_MS = 320L
        /** 키보드 하강 애니메이션 종료 후 1차·2차 최종 하단 캡슐 bounds 재확정 지연 (v0.9.8). */
        private const val IME_DROP_SETTLE_DEBOUNCE_MS = 320L
        private const val IME_DROP_SETTLE_FINAL_MS = 550L
        private const val MAX_ANCHOR_TRACE_LINES = AnchorDiagnosticsLog.MAX_ANCHOR_TRACE_LINES

        // v0.8.13 입력 박스 기준 상대 앵커 상수 (2026-12-23 재원씨 확정
        // 사양): 버튼 아래쪽 끝은 입력 박스 상단에서 5~10px 위, 가로는
        // 화면 엣지에서 일정 간격 안쪽. 종전 앵커 상수들(필드 gap·창
        // 모서리 inset·키보드 lift 등)은 상대 배치로 대체돼 제거했다.
        // 세로 간격(8px)은 v0.8.15부터 [AnchorMath.GAP_PX]가 소유한다.
        private const val EDGE_MARGIN_DP = 8

        /** 대기 아이콘의 투명도 (v0.8.13) — 대기 중에는 흐릿하게, 활성·녹음·전사 중에는 1.0. */
        private const val WAITING_ICON_ALPHA = 0.80f
        private const val ACTIVE_ICON_ALPHA = 1.0f

        /**
         * 대기 글리프 틴트 (v0.8.16). 대기 배경이 밝은 원반 + 어두운
         * 바깥 테두리(이중 톤)로 바뀌어, 글리프도 어두운 색이어야
         * 밝은·어두운 배경 양쪽에서 읽힌다. v0.8.15까지의 흰색 틴트는
         * 흰 배경 앱(페이스북 등)에서 링과 함께 거의 보이지 않았다.
         */
        private const val WAITING_GLYPH_COLOR = 0xFFFFFFFF.toInt()

        /** 실측 보정의 허용 오차 (px) — 이보다 클 때만 보정한다 (v0.8.16, 초과 판정은 v0.8.17). */
        private const val ANCHOR_CORRECTION_TOLERANCE_PX = 2

        /**
         * 실측 보정의 최대 연속 적용 횟수 (v0.8.16에서 2회, v0.8.17에서
         * 안전망 축소로 1회). v0.8.17부터 보정은 분할화면·팝업 등 예외
         * 모드에서만 동작한다 ([isExceptionalWindowMode]).
         */
        private const val MAX_ANCHOR_CORRECTIONS = 1

        /** 자가 삽입 텍스트 변경을 타이핑 가드에서 제외하는 유예 (v0.2.26). */
        private const val SELF_INSERT_GUARD_MS = 2_000L

        /** 임시 기본 위치(앵커가 정해지기 전)의 아래쪽 여백 (dp) — 내비게이션·제스처 영역을 피한다. 분리 대기 폴백은 v0.8.15부터 [AnchorMath.fallbackY]가 맡아 이 상수를 쓰지 않는다. */
        private const val DEFAULT_BOTTOM_MARGIN_DP = 24

        /** 녹음 중 두 번째 터치를 이만큼 누르고 있으면 취소로 판정한다 (2026-11-15). */
        private const val LONG_PRESS_CANCEL_MS = 600L

        /** 취소 햅틱 길이 — 시작·종료 햅틱(50ms)과 구분한다. */
        private const val CANCEL_VIBRATION_DURATION_MS = 150L

        /** 시작 안내 음성 재생 완료 콜백이 오지 않을 때 녹음 시작을 강제하는 상한. */
        private const val START_CUE_TIMEOUT_MS = 3_000L

        /**
         * 통신 채널 안내의 흐름 게이트 단위 (v0.2.5). 무음을 이 길이의
         * 청크로 흘리며 재생 헤드 전진을 샘플링한다. v0.2.4의 고정 무음
         * 프리롤(CUE_PREROLL_MS 700ms)은 폐기됐다 — 차종마다 채널 개방
         * 시간이 달라 고정 시간으로는 맞출 수 없기 때문이다.
         */
        private const val FLOW_GATE_CHUNK_MS = 100L
        private const val FLOW_GATE_SAMPLE_MS = 50L

        /**
         * 흐름 게이트 확인의 내부 상한 (v0.2.6). 이 시간 안에 헤드 전진이
         * 확인되지 않으면, 확인을 더 기다리지 않고 곧바로 음성을 재생한다
         * (fail-open) — v0.2.5처럼 게이트 대기가 전체 재생 상한을 먹어
         * 안내가 통째로 사라지는 일을 막기 위해서다.
         */
        private const val FLOW_GATE_MAX_MS = 700L

        /**
         * 재생 완료 대기의 여유 (v0.2.8). 마감은 play() 시점 + 전체
         * 스트림 길이 + 이 여유로 잡는다 — 소비 시작이 이 여유보다
         * 늦지만 않으면 음성이 마감에 잘리지 않는다. v0.2.4 실측의
         * 소비 개시 지연이 0.7~0.9초 수준이었으므로 그 배 가까이로
         * 잡았다. v0.2.6의 공유 마감용 여유(CUE_FINISH_MARGIN_MS)는
         * 공유 마감 구조 자체가 폐기돼 함께 제거했다.
         */
        private const val CUE_DRAIN_MARGIN_MS = 1_500L

        /**
         * 통신 채널 경로의 바깥쪽 안전 타임아웃 (v0.2.8). 내부 단계의
         * 설계 최악 합계 — 디코딩 상한 2초 + 본 재생 drain(스트림
         * 최대 약 2.5초 + 여유 1.5초) + 폴백 drain(음성 약 0.9초 +
         * 여유 1.5초) ≈ 8.4초 — 보다 길게 잡아, 안전망이 정상 재생을
         * 끊지 않게 한다. 폰 마이크 경로의 [START_CUE_TIMEOUT_MS]는
         * 무변경.
         */
        private const val BT_CUE_TIMEOUT_MS = 9_000L

        /** 프로브 해제 후 본 녹음 시작까지 두는 정리 여유 (v0.2.20, 설화씨 검수 반영; v0.2.22 스트림 게이트 정리에도 공용). */
        private const val PCM_PROBE_RELEASE_GRACE_MS = 50L

        /** PCM 프로브의 표본율 — 본 녹음과 같은 16kHz. */
        private const val PCM_PROBE_SAMPLE_RATE = 16_000

        /** 종료 안내 재생 완료 콜백이 안 올 때 라우팅 해제를 강제하는 안전 상한 (v0.2.19). */
        private const val END_CUE_TIMEOUT_MS = 3_000L

        /** SCO 해제 직후 폰 안내음 전 SCO 꺼짐 확인 상한 (v0.8.12, fail-open). */
        private const val SCO_OFF_WAIT_MAX_MS = 1_000L

        /** SCO 꺼짐 폴링 간격 (v0.8.12). */
        private const val SCO_OFF_POLL_MS = 50L

        /** 보조 이어폰 안내음 플레이어의 강제 해제 상한 (v0.8.12). */
        private const val SECONDARY_CUE_MAX_MS = 4_000L

        /**
         * 차량 스피커 개방 시차 꼬리 (v0.2.7 도입, v0.2.8 유지 결정).
         * 흐름 게이트 확인이 끝난 뒤 음성 앞에 같은 트랙으로 흘리는
         * 무음의 길이. 분석(analysis_v028_cue_regression.md)은 '스피커
         * 시차 단독 가설'을 약하다고 판정하고 꼬리 연장을 금지했지만,
         * 900ms 유지는 허용 범위 안에서 다음과 같이 판단했다: 꼬리가
         * 해로웠던 기전(공유 마감 안에서의 음성 후행 배치)은 v0.2.8의
         * play() 기준 마감이 전체 스트림을 보장하면서 사라졌고, 쓰기
         * 패턴과 무음 길이를 동시에 바꾸면 실차 판정이 모호해지며,
         * 게이트 확인 후에도 남는 잔여 시차(v0.2.4에서 700ms 프리롤
         * 뒤 첫 음절 잘림)를 덮을 무음은 여전히 필요하다. v0.2.8에서는
         * 예산으로 깎지 않고 전량을 전량 선행 쓰기에 포함한다.
         */
        private const val SPEAKER_LAG_TAIL_MS = 900L

        /** 안내 음성 디코딩용 코덱 대기 단위 (v0.2.4). */
        private const val CODEC_TIMEOUT_US = 10_000L

        /** 무음 판정용 WAV 상수 — AudioRecorder의 형식(16kHz·16bit·모노)과 같다. */
        private const val WAV_HEADER_BYTES = 44
        private const val PCM_BYTES_PER_SECOND = 32_000L

        /** 이보다 짧은 녹음은 전사하지 않고 버린다 — 탭 실수로 생기는 길이 (v0.2.3). */
        private const val MIN_SEND_DURATION_MS = 350L

        /**
         * 무음 판정 임계값 (16bit 풀스케일 32767 기준). 피크와 RMS가 둘 다
         * 이 값 이하일 때만 무음으로 본다 — 작은 목소리도 피크는 이보다
         * 훨씬 크게 나오므로, 잘라내지 않는 쪽으로 보수적으로 잡았다 (v0.2.3).
         */
        private const val SILENCE_PEAK_MAX = 600
        private const val SILENCE_RMS_MAX = 150.0

        /**
         * 프레임 단위 발화 판정 상수 (v0.2.18). 프레임은 100ms(1600샘플).
         * 임계값은 전부 "발화를 놓치지 않는 쪽"으로 잡았다 — 게이트가 버리는
         * 것은 모든 지표가 동시에 평탄 잡음을 가리킬 때뿐이다.
         */
        private const val FRAME_SAMPLES = 1600
        /** 발화 프레임으로 볼 최소 RMS (배경 배율 조건과 함께 max로 적용). */
        private const val SPEECH_FRAME_RMS_MIN = 250.0
        /** 발화 프레임 = 배경(중앙값)의 이 배율 이상. */
        private const val SPEECH_FRAME_NOISE_MULT = 2.5
        /** 평탄 잡음 판정을 적용할 최소 프레임 수 (이보다 짧으면 통계가 무의미). */
        private const val MIN_FRAMES_FOR_FLAT_TEST = 5
        /** 배경이 이보다 크면(주행 소음 등) 평탄 판정을 적용하지 않는다. */
        private const val FLAT_NOISE_FLOOR_MAX = 500.0
        /** 발화 프레임 비율이 이 미만일 때만 평탄 판정 후보가 된다. */
        private const val MIN_SPEECH_FRAME_RATIO = 0.02
        /** 가장 큰 프레임조차 이 값에 못 미쳐야 평탄 판정 후보가 된다. */
        private const val FLAT_PEAK_FRAME_MAX = 900.0
        /** 상위 5% 프레임이 배경의 이 배율 미만이어야 평탄 판정 후보가 된다. */
        private const val FLAT_P95_RATIO_MAX = 1.8
        /** 2차 판정: 발화 프레임 비율이 이 미만이면 음성 에너지가 약하다고 본다. */
        private const val LOW_SPEECH_RATIO = 0.10
        /** 2차 판정: 전체 RMS가 이 이하여도 음성 에너지가 약하다고 본다. */
        private const val LOW_SPEECH_RMS_MAX = 400.0

        /**
         * Whisper 무음·잡음 환각 특유의 상용구 (정규화 후 정확히 일치할 때만).
         * 단독으로는 차단 근거가 되지 않는다 — [RecordingEnergy.lowSpeechEnergy]와
         * 결합될 때만 폐기한다 (재원씨가 실제로 자주 보내는 말이므로).
         */
        private val HALLUCINATION_STOCK_PHRASES = setOf(
            "감사합니다",
            "고맙습니다",
            "수고하셨습니다",
            "안녕하세요",
            "시청해주셔서감사합니다",
            "thankyou",
            "thanksforwatching",
            "thankyouforwatching",
        )

        /** 자막·광고 안내문 환각의 조각들 (정규화 기준, 긴 것부터 걷어낸다). */
        private val CAPTION_NOTICE_FRAGMENTS = listOf(
            "자막제공및",
            "광고를포함하고있습니다",
            "광고를포함합니다",
            "자막제공",
            "광고포함",
        )

        /** 서버가 쓰는 프롬프트의 기본 문맥 원문 — 에코 판정의 대조 기준 (v0.2.23부터 SettingsStore.BASE_PROMPT가 단일 원본). */
        private const val SERVER_PROMPT_HINT = SettingsStore.BASE_PROMPT

        /** 프롬프트 에코로 볼 최소 정규화 길이 — 짧은 우연의 일치를 배제한다. */
        private const val PROMPT_ECHO_MIN_LEN = 8

        /**
         * 시작 안내 스트림 게이트의 조건 단계 상한 (v0.2.22). 세 신호
         * (입력 PCM 개통·SCO 라우팅 확정·헤드 버퍼 전량 전진)가 이 마감을
         * 공유한다. 지나면 라우팅 확정 여부에 따라 채널 재생(fail-open)
         * 또는 폰 스피커 폴백으로 갈린다. 콜드 스타트 PCM 개통 실측
         * (826~1083ms)의 두 배 이상으로 잡아, 정상 범위에서는 상한이
         * 아니라 신호가 먼저 갖춰져 게이트가 끝난다.
         */
        private const val OUTPUT_GATE_CAP_MS = 2_500L

        /**
         * 헤드유닛 앰프 개방용 무음 패딩 (v0.2.22, 설화씨 교차검증).
         * 게이트 조건이 충족된 뒤에도 이만큼 무음을 더 흘리고 나서
         * 안내를 이어 붙인다 — 재생 헤드 전진은 HAL 버퍼 인계 시점일
         * 뿐, 차량 앰프의 뮤트 해제(보통 150~350ms)를 보장하지 않기
         * 때문이다. 지정 범위 150~200ms의 중간값.
         */
        private const val AMP_PADDING_MS = 180L

        /** 시작 탭 접수 햅틱 길이 (v0.2.22) — 녹음 시작 신호 햅틱(50ms)보다 짧게 해 구분한다. */
        private const val TAP_ACK_VIBRATION_DURATION_MS = 25L

        /** 녹음 중 표시 "R"의 빨간색. */
        private val RECORD_MARK_COLOR = Color.rgb(255, 59, 48)
    }
}
