package com.jaewon.malgeul

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * 블루투스 통화 장치(이어폰·차량 핸즈프리 등)의 마이크로 녹음 입력을 돌리는 라우터.
 *
 * v0.1.10에서 비동기 라우팅으로 교체한 이유 (실기기 증거: Fold6 + AirPods에서
 * 라벨이 "🎙 휴대폰"으로 표시됨 — EV6 핸즈프리에서는 기존 경로로 동작했음):
 *
 * 1) 열거 전제 실패 — v0.1.9까지의 동기 경로는 API 31+에서
 *    availableCommunicationDevices에 TYPE_BLUETOOTH_SCO/BLE_HEADSET가 이미
 *    열거될 때만 setCommunicationDevice()를 시도했다. 그런데 그 목록에는
 *    "지금 통신 장치로 쓸 수 있는 장치"만 들어가는데, AirPods 같은 헤드셋은
 *    평소 A2DP 미디어 장치로만 연결돼 있고 오디오 모드가 MODE_IN_COMMUNICATION으로
 *    바뀌어 SCO 링크가 열리기 전에는 통신 장치 목록에 나타나지 않는 경우가 많다.
 *    기존 코드는 API 31+에서 모드 전환도 startBluetoothSco()도 하지 않았으므로
 *    열거가 비어 즉시 false → 폰 마이크 폴백이었다. 차량 핸즈프리는 HFP가
 *    상시 통신 장치로 열거되는 편이라 기존 경로로도 우연히 동작했다.
 *
 * 2) 연결 확인 부재 — setCommunicationDevice()의 true는 "지정 요청 수락"일 뿐
 *    SCO 오디오 링크가 실제로 열렸다는 뜻이 아니다. 기존 코드는 지정 직후 바로
 *    AudioRecord를 시작해, 링크가 열리기 전 입력이 폰 마이크로 들어갈 수 있었다.
 *
 * 새 흐름 (routeAsync):
 * 0) 연결된 블루투스 오디오 기기가 아예 없으면 SCO 대기를 건너뛰고 즉시
 *    false — 폰 마이크로 시작한다 (code 17, 2026-11-15: 기기가 없는 집에서
 *    매번 최대 SCO_WAIT_TIMEOUT_MS를 기다리던 딜레이 제거). 단 "없음" 판정은
 *    통신 장치 목록 하나로 하지 않는다 — 1)의 사례처럼 A2DP로만 연결된
 *    헤드셋은 통신 장치 목록에 없어도 라우팅할 수 있으므로, 입·출력 장치
 *    열거와 HEADSET/A2DP/LE_AUDIO 프로파일 연결 상태까지 모두 없을 때만
 *    "없음"으로 선언한다. 판정 중 예외가 나면 기기가 있을 수 있다고 보고
 *    기존 흐름을 따른다 (기기 연결 시 동작은 종전과 완전히 동일).
 * 1) AudioManager.mode를 MODE_IN_COMMUNICATION으로 바꾼다.
 * 2) 열거되는 장치가 있으면 setCommunicationDevice()를 시도하고,
 *    없더라도 startBluetoothSco()로 SCO 링크를 강제로 연다 (API 31+ 포함).
 * 3) SCO 연결 확인(ACTION_SCO_AUDIO_STATE_UPDATED의 CONNECTED 브로드캐스트
 *    또는 isBluetoothScoOn 폴링)까지 최대 SCO_WAIT_TIMEOUT_MS만 기다린다.
 *    BLE 헤드셋은 SCO가 없으므로 setCommunicationDevice 성공 자체를 확인으로 본다.
 * 4) 시간 안에 확인되지 않으면 전부 되돌리고 false — 폰 마이크로 폴백한다.
 *    콜백의 true는 "확인됨"인 경우뿐이라, 라벨·기록이 시도만 한 라우팅을
 *    블루투스로 표시하는 일은 없다.
 *
 * 사용법: 녹음 시작 전에 routeAsync()를 부르고, 콜백(true/false)에서 녹음을 시작한다.
 * 녹음이 끝나면(정상 종료·취소 모두) release()를 반드시 부른다.
 * 대기 중에 release()가 먼저 불리면 콜백은 불리지 않는다.
 *
 * 예열(pre-warm, v0.2.2): SCO 링크는 열리는 데 1~2초가 걸려, 녹음 시작
 * 시점에 routeAsync로 열면 사용자가 그만큼 기다려야 한다. 그래서 플로팅
 * 버튼이 떠 있는 동안 preWarm()으로 링크를 미리 열어 둔다. 예열이 끝나
 * 있으면 routeAsync가 세션을 그대로 물려받아 대기 없이 확정하고, 아직
 * 연결 중이면 콜백을 붙여 같은 세션의 결과를 받는다. 녹음이 정상 종료되면
 * releaseToWarm()이 링크를 예열 상태로 되돌려 연속 받아쓰기도 빠르게
 * 시작하게 한다. 예열은 WARM_EXPIRE_MS가 지나면 자동 해제되고, 기기
 * 연결이 끊기거나 토글이 꺼져도 해제된다 — SCO를 무기한 열어 두면
 * 배터리와 미디어 오디오 라우팅에 부작용이 있기 때문이다.
 */
object BluetoothAudioRouter {

    private const val TAG = "BtAudioRouter"

    /**
     * 차량 장치 이름 단서 (v0.2.18) — 블루투스 클래스로 판정되지 않을 때의
     * 보조 신호. "car" 단독은 오탐(예: Scarlett)이 있어 넣지 않는다.
     */
    private val VEHICLE_NAME_KEYWORDS = listOf(
        "ev6", "ev9", "kia", "hyundai", "genesis", "vehicle",
        "handsfree", "hands-free", "carplay", "car audio", "자동차",
    )


    /**
     * SCO 연결 확립 신호(SCO_AUDIO_STATE_CONNECTED) 대기 상한.
     * v0.2.3부터는 이 확인이 끝나야 시작 안내 음성이 재생되고 그 뒤에 녹음이
     * 시작되는 상태 기반 순서(2026-11-18 재원씨 확정)의 첫 단계라, EV6처럼
     * 채널이 느리게 열리는 기기까지 덮도록 3초로 둔다. 고정 지연이 아니라
     * 신호가 오면 즉시 다음 단계로 넘어가고, 신호가 끝내 안 올 때만 이
     * 상한에서 폰 마이크로 폴백하는 무한 대기 방지용이다.
     */
    private const val SCO_WAIT_TIMEOUT_MS = 3000L
    private const val SCO_POLL_INTERVAL_MS = 100L

    /**
     * 예열 유지 상한 — 이 시간이 지나면 링크를 해제한다. 운전 중 연속
     * 받아쓰기 간격은 충분히 덮으면서, SCO를 열어 둔 채 방치하는
     * 부작용(배터리·미디어 소리가 핸즈프리로 나가는 현상)은 제한한다.
     */
    private const val WARM_EXPIRE_MS = 90_000L

    /** 차량 판정용 프로파일 조회 캐시 유효 시간 (v0.2.19). */
    private const val VEHICLE_KEYS_CACHE_MS = 30_000L

    @Volatile
    private var confirmedRouted = false

    /** 지금 입력이 블루투스 마이크로 확정 라우팅돼 있는지 (연결 확인 후 release 전까지 true). */
    val isBluetoothRouted: Boolean
        get() = confirmedRouted

    @Volatile
    private var warmReady = false

    /** 예열이 끝나 다음 녹음이 대기 없이 시작될 수 있는 상태인지. */
    val isWarmedUp: Boolean
        get() = warmReady

    /**
     * 지금 지정돼 있는 통신 장치의 id (v0.2.18). 서비스가 시작 안내 재생
     * 전에 "그 장치가 실제 활성 통신 장치인지"를 대조하는 데 쓴다.
     * 지정된 장치가 없으면 null.
     */
    @Volatile
    var selectedCommunicationDeviceId: Int? = null
        private set

    /** 지정된 통신 장치가 차량(핸즈프리/카 오디오) 장치인지 (v0.2.18). */
    @Volatile
    var selectedDeviceIsVehicle: Boolean = false
        private set

    /** 지정된 통신 장치의 표시 이름 (로그·진단용, v0.2.18). */
    @Volatile
    var selectedDeviceName: String? = null
        private set

    /**
     * 지금 지정돼 있는 통신 장치의 [AudioDeviceInfo] 실물 (v0.2.19).
     * 안내 큐 플레이어의 preferred device 지정에 쓴다 — USAGE만으로는
     * OS가 기본 통신 장치를 고르지만, 예열·다중 장치 상황에서는 지정했던
     * 바로 그 장치로 나가도록 못 박는 편이 확실하다. 못 찾으면 null.
     */
    fun selectedDevice(context: Context): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val id = selectedCommunicationDeviceId ?: return null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return try {
            am.availableCommunicationDevices.firstOrNull { it.id == id }
        } catch (e: Exception) {
            Log.w(TAG, "지정 통신 장치 실물 조회 실패", e)
            null
        }
    }

    // 차량 판정용 프로파일 조회 결과 캐시 (v0.2.19). HEADSET 프로파일이
    // "Profile not supported" 예외를 내는 기기(삼성 One UI)에서 폴 틱마다
    // vehicleDeviceKeys가 불려 같은 예외 로그가 반복되던 노이즈를 막는다.
    @Volatile
    private var vehicleKeysCache: Set<String>? = null

    @Volatile
    private var vehicleKeysCacheAtMs: Long = 0L

    private fun clearSelection(s: Session) {
        if (s.deviceSet && selectedCommunicationDeviceId == s.setDeviceId) {
            selectedCommunicationDeviceId = null
            selectedDeviceIsVehicle = false
            selectedDeviceName = null
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 진행 중이거나 확정된 라우팅 세션. 메인 스레드에서만 다룬다. */
    private var session: Session? = null
    private var sessionSeq = 0

    private class Session(
        val id: Int,
        val appContext: Context,
        val audioManager: AudioManager,
        var callback: ((Boolean) -> Unit)?,
        val previousMode: Int,
    ) {
        var modeChanged = false
        var deviceSet = false

        /** 지정한 통신 장치의 id·타입·차량 여부 (v0.2.18, 차량 우선 전환 판정용). */
        var setDeviceId: Int? = null
        var setDeviceType: Int = -1
        var setDeviceIsVehicle: Boolean = false
        var scoStarted = false
        var scoConnected = false
        var receiver: BroadcastReceiver? = null
        var pollRunnable: Runnable? = null
        var startedAt = 0L

        /** 예열 세션 여부. true이고 callback이 null이면 녹음 없이 링크만 유지하는 상태다. */
        var warm = false

        /** 예열 만료 타이머. */
        var expiryRunnable: Runnable? = null

        /** 예열 중 기기 연결 끊김을 감시하는 리시버 (예열 세션 전용). */
        var guardReceiver: BroadcastReceiver? = null

        /** 콜백 통지까지 끝났거나 release로 무효화된 상태. */
        var finished = false
    }

    private enum class SetResult { NONE, SCO, BLE }

    /**
     * 블루투스 마이크 라우팅을 비동기로 시도한다. 콜백은 메인 스레드에서 최대 한 번 불리며,
     * true는 "블루투스 경로로 오디오가 들어오는 것이 확인됨", false는 "폰 마이크 폴백"이다.
     */
    fun routeAsync(context: Context, callback: (Boolean) -> Unit) {
        // 예열 세션이 있으면 물려받는다 — 링크를 새로 여는 대기를 없애는 게
        // 예열의 목적이다. 예열 완료 상태면 즉시 확정하고, 아직 연결 중이면
        // 콜백을 붙여 진행 중인 세션의 확인/실패를 그대로 받는다.
        val existing = session
        if (existing != null && existing.warm && existing.callback == null) {
            cancelWarmExpiry(existing)
            unregisterWarmGuard(existing)
            existing.warm = false
            existing.finished = false
            existing.callback = callback
            val wasReady = warmReady
            warmReady = false
            if (wasReady) {
                confirmedRouted = true
                Log.i(TAG, "예열된 블루투스 링크로 대기 없이 라우팅 확정")
                val cb = existing.callback
                existing.callback = null
                existing.finished = true
                cb?.invoke(true)
            }
            return
        }
        // 이전 세션이 남아 있으면 콜백 없이 정리한다 (호출자는 동시 호출을 막지만 방어적으로).
        session?.let { teardown(it) }
        session = null
        confirmedRouted = false
        warmReady = false

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager == null) {
            callback(false)
            return
        }
        if (!hasBluetoothPermission(context)) {
            Log.i(TAG, "BLUETOOTH_CONNECT 권한 없음 — 폰 마이크로 진행")
            callback(false)
            return
        }

        // 0) 연결된 블루투스 오디오 기기가 아예 없으면 모드 전환·SCO 대기를
        //    건너뛰고 즉시 폰 마이크로 폴백한다 (code 17). 기기가 조금이라도
        //    연결돼 있으면 이 분기를 타지 않고 아래 기존 흐름이 그대로 돈다.
        if (!hasAnyBluetoothAudioDevice(context, audioManager)) {
            Log.i(TAG, "연결된 블루투스 오디오 기기 없음 — 대기 없이 폰 마이크로 진행")
            callback(false)
            return
        }

        val s = Session(
            id = ++sessionSeq,
            appContext = context.applicationContext,
            audioManager = audioManager,
            callback = callback,
            previousMode = audioManager.mode,
        )
        session = s
        s.startedAt = SystemClock.uptimeMillis()

        // 1) 통신 모드로 전환 — 이걸 바꿔야 SCO 장치가 통신 장치 목록에 나타나는 기기가 많다.
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            s.modeChanged = true
        } catch (e: Exception) {
            Log.w(TAG, "MODE_IN_COMMUNICATION 설정 실패", e)
        }

        // 2) SCO 연결 완료 브로드캐스트 수신 준비 (폴링과 병행 — 먼저 잡히는 쪽이 확정한다)
        registerScoReceiver(s)

        // 3) 이미 SCO 링크가 올라와 있으면 바로 확정
        if (isScoOn(audioManager)) {
            s.scoConnected = true
            trySetCommunicationDevice(s)
            confirmSuccess(s)
            return
        }

        // 4) 열거되는 장치가 있으면 지정 시도. BLE는 지정 성공이 곧 확정이다.
        if (trySetCommunicationDevice(s) == SetResult.BLE) {
            confirmSuccess(s)
            return
        }

        // 5) SCO 링크를 강제로 연다 — 장치가 아직 열거되지 않아도 이 호출이 링크를 만든다.
        startSco(s)

        // 6) 연결 확인까지 폴링 (상한 있음)
        schedulePoll(s)
    }

    /**
     * 블루투스 링크를 미리 열어 둔다 (예열). 플로팅 버튼이 화면에 붙을 때와
     * 토글이 켜질 때 호출한다. 이미 세션(라우팅 중·예열 중·예열 완료)이
     * 있으면 아무것도 하지 않는다. 권한이 없거나 연결된 블루투스 오디오
     * 기기가 없으면 조용히 물러난다 — 녹음 시작 시 routeAsync가 종전
     * 흐름으로 처리한다. 예열 확인/실패는 콜백 없이 내부 상태로만 남는다.
     */
    fun preWarm(context: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { preWarm(context) }
            return
        }
        if (session != null) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return
        if (!hasBluetoothPermission(context)) return
        if (!hasAnyBluetoothAudioDevice(context, audioManager)) return

        val s = Session(
            id = ++sessionSeq,
            appContext = context.applicationContext,
            audioManager = audioManager,
            callback = null,
            previousMode = audioManager.mode,
        )
        s.warm = true
        session = s
        s.startedAt = SystemClock.uptimeMillis()

        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            s.modeChanged = true
        } catch (e: Exception) {
            Log.w(TAG, "예열: MODE_IN_COMMUNICATION 설정 실패", e)
        }
        registerScoReceiver(s)
        registerWarmGuard(s)

        if (isScoOn(audioManager)) {
            s.scoConnected = true
            trySetCommunicationDevice(s)
            confirmSuccess(s)
            return
        }
        if (trySetCommunicationDevice(s) == SetResult.BLE) {
            confirmSuccess(s)
            return
        }
        startSco(s)
        schedulePoll(s)
    }

    /**
     * 녹음이 정상 종료된 뒤 라우팅을 예열 상태로 되돌린다.
     * 확정된 블루투스 세션이 있으면 링크·모드·장치 지정을 유지한 채 예열로
     * 전환하고 만료 타이머를 새로 건다. 세션이 없으면(폰 마이크로 녹음했거나
     * 라우팅이 실패했던 경우) 새로 예열을 시도한다.
     */
    fun releaseToWarm(context: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { releaseToWarm(context) }
            return
        }
        confirmedRouted = false
        val s = session
        if (s == null) {
            preWarm(context)
            return
        }
        if (s.warm) {
            if (warmReady) scheduleWarmExpiry(s)
            return
        }
        if (s.deviceSet || s.scoStarted || s.modeChanged) {
            s.callback = null
            s.warm = true
            s.finished = true
            warmReady = true
            registerWarmGuard(s)
            scheduleWarmExpiry(s)
            Log.i(TAG, "녹음 종료 — 블루투스 링크를 예열 상태로 유지")
        } else {
            session = null
            teardown(s)
            preWarm(context)
        }
    }

    /** 예열만 해제한다. 녹음 라우팅 세션은 건드리지 않는다. */
    fun releaseWarm(context: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { releaseWarm(context) }
            return
        }
        val s = session ?: return
        if (!s.warm) return
        session = null
        warmReady = false
        s.callback = null
        s.finished = true
        teardown(s)
        Log.i(TAG, "블루투스 예열 해제")
    }

    /** 라우팅을 해제해 입력을 폰 기본값으로 되돌리고 오디오 모드도 원래대로 복원한다. */
    fun release(context: Context) {
        val s = session ?: run {
            confirmedRouted = false
            warmReady = false
            return
        }
        session = null
        // 대기 중이던 콜백은 더 이상 부르지 않는다 (서비스 종료 경로에서만 이 상태로 불린다).
        s.callback = null
        s.finished = true
        teardown(s)
        confirmedRouted = false
        warmReady = false
    }

    private fun schedulePoll(s: Session) {
        val runnable = Runnable { pollTick(s) }
        s.pollRunnable = runnable
        mainHandler.postDelayed(runnable, SCO_POLL_INTERVAL_MS)
    }

    private fun pollTick(s: Session) {
        if (session !== s || s.finished) return
        val am = s.audioManager
        if (s.scoConnected || isScoOn(am)) {
            s.scoConnected = true
            // 링크가 생긴 뒤에야 목록에 나타나는 기기도 지정까지 맞춰 둔다 (성공 조건은 아님).
            // 차량 장치가 뒤늦게 나타나면 그쪽으로 갈아타는 판정까지 포함된다 (v0.2.18).
            trySetCommunicationDevice(s)
            confirmSuccess(s)
            return
        }
        // 모드 전환·SCO 시작 뒤에야 목록에 나타나는 기기를 매 틱 다시 찾는다.
        // 이미 지정했어도 차량 장치가 새로 나타나면 우선순위에 따라 전환한다 (v0.2.18).
        if (trySetCommunicationDevice(s) == SetResult.BLE) {
            confirmSuccess(s)
            return
        }
        if (SystemClock.uptimeMillis() - s.startedAt >= SCO_WAIT_TIMEOUT_MS) {
            failAndRollback(s)
            return
        }
        schedulePoll(s)
    }

    private fun confirmSuccess(s: Session) {
        if (s.finished) return
        if (s.warm && s.callback == null) {
            // 예열 확정 — 콜백 없이 링크만 유지하고 만료 타이머를 건다.
            // routeAsync가 이 세션을 물려받으면 타이머·가드는 그쪽에서 정리한다.
            s.finished = true
            stopWaiting(s)
            warmReady = true
            scheduleWarmExpiry(s)
            Log.i(TAG, "블루투스 예열 완료 — 다음 녹음은 대기 없이 시작된다")
            return
        }
        s.finished = true
        stopWaiting(s) // 폴링·리시버만 정리하고, 라우팅 자체(모드·장치·SCO)는 유지한다
        confirmedRouted = true
        Log.i(TAG, "블루투스 마이크 라우팅 확정 (deviceSet=${s.deviceSet})")
        val cb = s.callback
        s.callback = null
        cb?.invoke(true)
    }

    private fun failAndRollback(s: Session) {
        if (s.finished) return
        s.finished = true
        Log.i(TAG, "블루투스 라우팅 시간 초과 — 폰 마이크로 폴백")
        teardown(s)
        if (session === s) session = null
        val cb = s.callback
        s.callback = null
        cb?.invoke(false)
    }

    /** 예열 만료 타이머를 건다 — 만료되면 예열 세션을 조용히 해제한다. */
    private fun scheduleWarmExpiry(s: Session) {
        cancelWarmExpiry(s)
        val runnable = Runnable {
            if (session === s && s.warm && s.callback == null) {
                Log.i(TAG, "블루투스 예열 만료 — 링크 해제")
                session = null
                warmReady = false
                s.finished = true
                teardown(s)
            }
        }
        s.expiryRunnable = runnable
        mainHandler.postDelayed(runnable, WARM_EXPIRE_MS)
    }

    private fun cancelWarmExpiry(s: Session) {
        s.expiryRunnable?.let { mainHandler.removeCallbacks(it) }
        s.expiryRunnable = null
    }

    /**
     * 예열 중 기기 연결이 끊기면 예열을 해제한다. ACL 끊김은 언제든 해제로
     * 이어지지만, SCO 끊김 브로드캐스트는 연결 시도 중에도 올 수 있어
     * 예열이 확정된(warmReady) 뒤에만 해제로 이어지게 한다.
     */
    private fun registerWarmGuard(s: Session) {
        if (s.guardReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (session !== s || !s.warm || s.callback != null) return
                val drop = when (intent?.action) {
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> true
                    AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED ->
                        warmReady &&
                            intent.getIntExtra(
                                AudioManager.EXTRA_SCO_AUDIO_STATE, -1
                            ) == AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                    else -> false
                }
                if (drop) {
                    Log.i(TAG, "예열 중 블루투스 연결 끊김 — 예열 해제")
                    session = null
                    warmReady = false
                    s.finished = true
                    teardown(s)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                s.appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                s.appContext.registerReceiver(receiver, filter)
            }
            s.guardReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "예열 가드 리시버 등록 실패 — 만료 타이머만으로 진행", e)
        }
    }

    private fun unregisterWarmGuard(s: Session) {
        s.guardReceiver?.let { receiver ->
            try {
                s.appContext.unregisterReceiver(receiver)
            } catch (e: Exception) {
                Log.w(TAG, "예열 가드 리시버 해제 실패", e)
            }
        }
        s.guardReceiver = null
    }

    /** 대기 수단(폴링·리시버)만 정리한다. */
    private fun stopWaiting(s: Session) {
        s.pollRunnable?.let { mainHandler.removeCallbacks(it) }
        s.pollRunnable = null
        s.receiver?.let { receiver ->
            try {
                s.appContext.unregisterReceiver(receiver)
            } catch (e: Exception) {
                Log.w(TAG, "SCO 리시버 해제 실패", e)
            }
        }
        s.receiver = null
    }

    /** 라우팅으로 바꾼 것(통신 장치 지정·SCO·오디오 모드)을 전부 되돌린다. */
    @SuppressLint("MissingPermission")
    private fun teardown(s: Session) {
        stopWaiting(s)
        cancelWarmExpiry(s)
        unregisterWarmGuard(s)
        clearSelection(s)
        val am = s.audioManager
        if (s.deviceSet) {
            s.deviceSet = false
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
            } catch (e: Exception) {
                Log.w(TAG, "clearCommunicationDevice 실패", e)
            }
        }
        if (s.scoStarted) {
            s.scoStarted = false
            try {
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
            } catch (e: Exception) {
                Log.w(TAG, "stopBluetoothSco 실패", e)
            }
        }
        if (s.modeChanged) {
            s.modeChanged = false
            try {
                // 라우팅 전에 캡처한 모드로 복원한다 (평상시에는 MODE_NORMAL).
                am.mode = s.previousMode
            } catch (e: Exception) {
                Log.w(TAG, "오디오 모드 복원 실패", e)
            }
        }
    }

    /**
     * 통신 장치 후보 중 우선순위가 가장 높은 것을 지정한다 (v0.2.18에서
     * 차량 우선으로 교체).
     *
     * 종전에는 열거 순서 첫 번째를 그대로 골랐는데, EV6와 블루투스 이어폰이
     * 함께 연결돼 있으면 이어폰이 먼저 잡혀 녹음·안내의 제어권이 이어폰으로
     * 넘어가고 차 스피커로 나가던 소리까지 끊겼다 (2026-11-19 실차). 재원씨
     * 기준은 차량 단독 연결이 기준 상황이고, 차량이 연결돼 있을 때는 안내가
     * 차량 스피커로 나가는 것이 안전상 필수다. 그래서 순위를 명시한다:
     * 1) 차량 장치 (블루투스 클래스 CAR_AUDIO/HANDSFREE, 또는 이름 단서)
     * 2) 그 안에서는 SCO(HFP) 장치를 BLE보다 먼저
     * 이미 다른 장치를 지정한 상태에서 차량 장치가 뒤늦게 열거되면, 확정
     * 전에만 차량으로 갈아탄다. 차량이 아닌 장치끼리는 종전처럼 열거
     * 순서(순위 동률 시 첫 번째)를 유지한다.
     */
    @SuppressLint("MissingPermission") // 권한은 routeAsync 진입 시 hasBluetoothPermission으로 확인한다
    private fun trySetCommunicationDevice(s: Session): SetResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return SetResult.NONE
        val am = s.audioManager
        val candidates = try {
            am.availableCommunicationDevices.filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        } catch (e: Exception) {
            Log.w(TAG, "통신 장치 조회 실패", e)
            emptyList()
        }
        if (candidates.isEmpty()) return SetResult.NONE
        val vehicleKeys = vehicleDeviceKeys(s.appContext)
        val best = candidates
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<AudioDeviceInfo>> {
                    isVehicleDevice(it.value, vehicleKeys)
                }.thenByDescending {
                    if (it.value.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) 1 else 0
                }.thenBy { it.index }
            )
            .first().value
        val bestIsVehicle = isVehicleDevice(best, vehicleKeys)
        if (s.deviceSet) {
            if (s.setDeviceId == best.id) {
                return if (best.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    SetResult.BLE
                } else {
                    SetResult.SCO
                }
            }
            // 이미 지정한 장치가 있고 새 1순위가 차량이 아니거나, 지금 장치도
            // 차량이면 종전 지정을 유지한다 — 확정 전 차량 등장 시에만 전환.
            if (!bestIsVehicle || s.setDeviceIsVehicle) {
                return if (s.setDeviceType == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    SetResult.BLE
                } else {
                    SetResult.SCO
                }
            }
            Log.i(TAG, "차량 장치 발견 — 통신 장치를 차량으로 전환: ${best.productName}")
        }
        val ok = try {
            am.setCommunicationDevice(best)
        } catch (e: Exception) {
            Log.w(TAG, "setCommunicationDevice 실패", e)
            false
        }
        if (!ok) return SetResult.NONE
        s.deviceSet = true
        s.setDeviceId = best.id
        s.setDeviceType = best.type
        s.setDeviceIsVehicle = bestIsVehicle
        selectedCommunicationDeviceId = best.id
        selectedDeviceIsVehicle = bestIsVehicle
        selectedDeviceName = best.productName?.toString()
        Log.i(TAG, "통신 장치 지정: ${best.productName} (type=${best.type}, vehicle=$bestIsVehicle)")
        return if (best.type == AudioDeviceInfo.TYPE_BLE_HEADSET) SetResult.BLE else SetResult.SCO
    }

    /**
     * HEADSET 프로파일에 연결된 장치 중 블루투스 클래스가 차량용
     * (CAR_AUDIO·HANDSFREE)인 것들의 주소·이름 집합. [AudioDeviceInfo]는
     * 장치 클래스를 노출하지 않아, 프로파일 연결 장치와 주소/이름으로
     * 대조해 차량 여부를 판정한다. 조회가 실패하면 빈 집합 — 이름 단서만으로
     * 판정이 이어진다.
     */
    @SuppressLint("MissingPermission") // 권한은 routeAsync/preWarm 진입 시 확인한다
    private fun vehicleDeviceKeys(context: Context): Set<String> {
        // v0.2.19: 짧은 캐시 — 폴 틱마다 프로파일을 다시 조회하지 않는다.
        // 차량 장치 집합은 세션 도중 바뀌지 않으므로 30초면 충분하다.
        val cached = vehicleKeysCache
        if (cached != null &&
            SystemClock.uptimeMillis() - vehicleKeysCacheAtMs < VEHICLE_KEYS_CACHE_MS
        ) {
            return cached
        }
        val keys = HashSet<String>()
        try {
            val manager =
                context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    ?: return keys
            val devices = manager.getConnectedDevices(BluetoothProfile.HEADSET)
            for (device in devices) {
                val deviceClass = try {
                    device.bluetoothClass?.deviceClass
                } catch (e: Exception) {
                    null
                }
                if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
                ) {
                    try {
                        device.address?.lowercase()?.let { keys.add(it) }
                    } catch (e: Exception) {
                        // 주소 조회 실패는 이름 단서로 대체한다
                    }
                    try {
                        device.name?.lowercase()?.let { keys.add(it) }
                    } catch (e: Exception) {
                        // 이름 조회 실패는 주소 단서로 대체한다
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "차량 장치 판정용 프로파일 조회 실패 — 이름 단서만으로 진행", e)
        }
        vehicleKeysCache = keys
        vehicleKeysCacheAtMs = SystemClock.uptimeMillis()
        return keys
    }

    /** 통신 장치 후보가 차량 장치인지 — 프로파일 대조(주소·이름) 또는 이름 단서로 판정한다. */
    private fun isVehicleDevice(device: AudioDeviceInfo, vehicleKeys: Set<String>): Boolean {
        val name = device.productName?.toString()?.lowercase().orEmpty()
        val address = try {
            device.address
        } catch (e: Exception) {
            null
        }?.lowercase().orEmpty()
        if (address.isNotEmpty() && address in vehicleKeys) return true
        if (name.isNotEmpty() && name in vehicleKeys) return true
        return VEHICLE_NAME_KEYWORDS.any { name.contains(it) }
    }

    @SuppressLint("MissingPermission")
    private fun startSco(s: Session) {
        try {
            @Suppress("DEPRECATION")
            s.audioManager.startBluetoothSco()
            s.scoStarted = true
        } catch (e: Exception) {
            Log.w(TAG, "startBluetoothSco 실패", e)
        }
    }

    private fun isScoOn(am: AudioManager): Boolean = try {
        @Suppress("DEPRECATION")
        am.isBluetoothScoOn
    } catch (e: Exception) {
        false
    }

    private fun registerScoReceiver(s: Session) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) return
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                if (state != AudioManager.SCO_AUDIO_STATE_CONNECTED) return
                s.scoConnected = true
                // 다음 폴 틱을 기다리지 않고 즉시 확정한다.
                if (session === s && !s.finished) {
                    trySetCommunicationDevice(s)
                    confirmSuccess(s)
                }
            }
        }
        val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                s.appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                s.appContext.registerReceiver(receiver, filter)
            }
            s.receiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "SCO 리시버 등록 실패 — 폴링만으로 진행", e)
        }
    }

    /**
     * 라우팅을 시도할 만한 블루투스 오디오 기기가 연결돼 있는지 본다 (code 17).
     *
     * 통신 장치 목록(availableCommunicationDevices)만으로 판단하지 않는 이유:
     * A2DP로만 연결된 헤드셋은 통신 모드 전환 전에는 그 목록에 나타나지
     * 않지만(v0.1.10 실기기 증거), 모드 전환 + startBluetoothSco로 라우팅할
     * 수 있다. 그래서 ① 통신 장치 목록 ② 입·출력 장치 열거 ③ HEADSET/
     * A2DP/LE_AUDIO 프로파일 연결 상태 중 어느 하나라도 기기가 있으면
     * "있음"으로 판단해 기존 대기 흐름을 유지한다. 어느 신호에서도 기기를
     * 찾지 못했을 때만 "없음"이다. 판정 중 예외가 나면 안전하게 "있음"으로
     * 보고 기존 흐름을 따르게 한다 (기존 동작 보존).
     */
    @SuppressLint("MissingPermission") // 권한은 routeAsync 진입 시 hasBluetoothPermission으로 확인한다
    private fun hasAnyBluetoothAudioDevice(context: Context, am: AudioManager): Boolean {
        return try {
            // ① 통신 장치 목록 — trySetCommunicationDevice와 같은 타입 기준.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val comm = am.availableCommunicationDevices
                if (comm.any {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    }
                ) return true
            }
            // ② 입·출력 장치 열거 — A2DP로만 연결된 헤드셋도 여기서 잡힌다.
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            if (inputs.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
            ) return true
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            if (outputs.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
                }
            ) return true
            // ③ 프로파일 연결 상태 — 열거에 안 잡혀도 프로파일이 연결돼 있으면 기기가 있다.
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (adapter != null && adapter.isEnabled) {
                if (adapter.getProfileConnectionState(BluetoothProfile.HEADSET) ==
                    BluetoothProfile.STATE_CONNECTED
                ) return true
                if (adapter.getProfileConnectionState(BluetoothProfile.A2DP) ==
                    BluetoothProfile.STATE_CONNECTED
                ) return true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    adapter.getProfileConnectionState(BluetoothProfile.LE_AUDIO) ==
                    BluetoothProfile.STATE_CONNECTED
                ) return true
            }
            false
        } catch (e: Exception) {
            Log.w(TAG, "블루투스 기기 존재 판정 실패 — 기존 흐름으로 진행", e)
            true
        }
    }

    /**
     * 폰 마이크 세션 안내음(Recording/End)의 출력 장치를 명시적으로 고른다
     * (v0.8.12). 종전 폰 경로는 preferred device 없이 시스템 미디어 기본
     * 출력을 따랐고, 2026-12-21 실차 로그(SM-F956W)에서는
     * BLUETOOTH_CONNECT 권한이 없어 SCO 시도 자체 없이 폰 마이크로
     * 진행했으며 안내음 routed device는 null이었다.
     *
     * 최종 기준 (재원씨 확정 2026-12-21): 블루투스가 연결돼 있으면 차든
     * 이어셋이든 첫 번째로 잡히는 블루투스 출력으로 먼저 내보내고, 폰
     * 스피커 동시 재생을 보험으로 유지한다. 폰은 이어폰 착용 여부를
     * 모르고 비활성 연결에 묻힐 수도 있어, 한쪽만 고르면 반대 상황에서
     * 안 들리기 때문이다. 블루투스가 없으면 유선/USB, 그것도 없으면
     * 스피커만. 장치 이름은 권한이 없으면 가려질 수 있으나 타입·id
     * 기준 지정은 그대로 된다.
     */
    /** 폰 안내음 동시 재생 장치 쌍 — 스피커(보험)와 보조 장치(있을 때만). */
    data class PhoneCueDevices(
        val speaker: AudioDeviceInfo?,
        val secondary: AudioDeviceInfo?,
    )

    fun phoneCueOutputDevices(context: Context): PhoneCueDevices {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return PhoneCueDevices(null, null)
        val outputs = try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        } catch (e: Exception) {
            Log.w(TAG, "폰 안내음: 출력 장치 열거 실패 — 기본 라우팅", e)
            return PhoneCueDevices(null, null)
        }
        val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        // 첫 번째 블루투스 출력 — 열거 순서 그대로, 차/이어셋 구분 없이.
        val bluetooth = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        if (bluetooth != null) {
            val all = outputs.filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
            }
            Log.i(
                TAG,
                "폰 안내음 보조 장치: 첫 번째 블루투스 ${bluetooth.productName} " +
                    "(type=${bluetooth.type}, id=${bluetooth.id}) / 전체 " +
                    all.joinToString { "${it.productName}(type=${it.type},id=${it.id})" }
            )
            return PhoneCueDevices(speaker, bluetooth)
        }
        val wired = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
        ).firstNotNullOfOrNull { t -> outputs.firstOrNull { it.type == t } }
        if (wired != null) {
            Log.i(TAG, "폰 안내음 보조 장치: 유선/USB ${wired.productName} (type=${wired.type})")
            return PhoneCueDevices(speaker, wired)
        }
        Log.i(TAG, "폰 안내음: 보조 장치 없음 — 내장 스피커만 ${speaker?.productName}")
        return PhoneCueDevices(speaker, null)
    }

    fun hasBluetoothPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }
}
