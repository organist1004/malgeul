package com.jaewon.malgeul

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.jaewon.updatechecker.UpdateChecker
import com.jaewon.updatechecker.UpdateManifest
import java.io.File
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 설정 화면.
 * - 서버 URL / 기본 모델 편집·저장 (SettingsStore)
 * - 권한 상태 표시: 마이크, 접근성 서비스, 다른 앱 위에 표시
 *   (접근성은 등록값이 아니라 서비스 실연결 상태로 표시 — v0.2.4)
 * - 업데이트 감지 시 접근성 실연결이 죽어 있으면 재연결 안내 표시 (v0.2.4)
 * - 각 권한 설정 화면으로 이동하는 버튼
 */
class MainActivity : Activity() {

    private lateinit var settingsStore: SettingsStore
    private lateinit var apiClient: WhisperApiClient
    private lateinit var etServerUrl: EditText
    private lateinit var etServerPort: EditText
    private lateinit var llAdvancedServer: LinearLayout
    private lateinit var tvServerUrlGuide: TextView
    private lateinit var btnTestConnection: Button
    private lateinit var llReleaseBanner: LinearLayout
    private lateinit var tvReleaseBannerTitle: TextView
    private lateinit var tvReleaseBannerSummary: TextView
    private lateinit var btnReleaseUpdateNow: Button
    private lateinit var btnReleaseNotes: Button
    private lateinit var btnReleaseDismiss: Button
    private lateinit var btnCheckUpdates: Button
    private lateinit var tvUpdateCheckStatus: TextView
    private var activeUpdateDecision: UpdateManifest.UpdateDecision? = null
    private var currentVersionName: String = "0.0.0"
    private var currentVersionCode: Int = 0
    private lateinit var tvConnectionResult: TextView
    private lateinit var rgModel: RadioGroup
    private lateinit var rbTurbo: RadioButton
    private lateinit var rbRegular: RadioButton
    private lateinit var rbCohere: RadioButton
    private lateinit var tvPermissionStatus: TextView
    private lateinit var tvLastSource: TextView
    private lateinit var llUpdateNotice: LinearLayout

    // v0.8: 3탭 UI + 전사 기록
    private lateinit var transcriptionStore: TranscriptionStore
    private lateinit var scrollHome: ScrollView
    private lateinit var scrollHistory: ScrollView
    private lateinit var scrollSettings: ScrollView
    private lateinit var chipHomeServer: TextView
    private lateinit var tvHomeServer: TextView
    private lateinit var tvHomeModel: TextView
    private lateinit var tvHomeLast: TextView
    private lateinit var tvHomeFloatingState: TextView
    private lateinit var chipHomeQueue: TextView
    private lateinit var llHomeRecent: LinearLayout
    private lateinit var chipQueueCount: TextView
    private lateinit var llQueueList: LinearLayout
    private lateinit var llHistoryList: LinearLayout
    private var currentTab: Int = 0
    private var lastHistorySignature: String = ""

    // v1.0.1: 서버 공유 사용자 단어 상태 (/api/v1/words 단일 원본)
    private lateinit var btnRefreshWords: Button
    private lateinit var tvWordsStatus: TextView
    private lateinit var llHintWords: LinearLayout
    private lateinit var etHintWord: EditText
    private lateinit var btnAddHintWord: Button
    private lateinit var llWordCorrections: LinearLayout
    private lateinit var etCorrectionFrom: EditText
    private lateinit var etCorrectionTo: EditText
    private lateinit var btnAddCorrection: Button
    private var serverHintWords: List<String> = emptyList()
    private var serverCorrections: List<WordCorrection> = emptyList()
    private var wordsSyncInFlight: Boolean = false
    private var highlightedHintWord: String? = null
    private var highlightedCorrectionKey: String? = null
    private val highlightHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var clearHighlightRunnable: Runnable? = null
    private val hintRowViews = mutableMapOf<String, View>()
    private val correctionRowViews = mutableMapOf<String, View>()

    override fun attachBaseContext(newBase: Context) {
        // UI 언어 (v0.8.7): 수동 선택 > 시스템(한국어만) > 영어 순으로
        // 해석한 로케일로 리소스를 고정한다 (AppLocale 참조).
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // v0.8.8: edge-to-edge 인셋 처리. targetSdk 35(Android 15+)에서는
        // 콘텐츠가 상태바·액션바 아래로 그려지는 것이 강제되는데, 인셋을
        // 받지 않으면 루트 레이아웃이 화면 맨 위부터 그려져 자체 헤더가
        // 가려지고 탭 첫 줄이 잘려 보였다 (2026-12-17 재원씨 스크린샷).
        // 시스템 바 인셋을 루트 패딩으로 받아 콘텐츠 전체를 안쪽에 둔다.
        // 테마에서 프레임워크 액션바도 제거했다 (자체 그라데이션 헤더 사용).
        val rootLayout = findViewById<View>(R.id.rootLayout)
        rootLayout.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
            }
            insets
        }
        rootLayout.requestApplyInsets()

        settingsStore = SettingsStore(this)
        apiClient = WhisperApiClient(settingsStore)
        transcriptionStore = TranscriptionStore(this)

        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        val versionText = getString(R.string.version_format, packageInfo.versionName, versionCode)
        findViewById<TextView>(R.id.tvVersion).text = versionText
        findViewById<TextView>(R.id.tvVersionBottom).text = versionText

        // 업데이트 감지 (v0.2.4): 마지막으로 확인한 버전과 다르면 그 사이에
        // 업데이트가 설치된 것이다. 업데이트 직후에는 접근성 설정이 켜진
        // 채로 실제 서비스 연결만 죽어 있는 좀비 상태가 생길 수 있어
        // (2026-11-18 실측), 실연결이 죽어 있으면 아래 안내 영역을 띄워
        // 껐다 켜기를 유도한다 — 표시 여부는 refreshUpdateNotice가
        // onResume마다 실연결 상태로 다시 판단한다.
        val previousVersionCode = settingsStore.lastSeenVersionCode
        if (previousVersionCode != -1L && previousVersionCode != versionCode) {
            Log.i(TAG, "앱 업데이트 감지: 버전 $previousVersionCode -> $versionCode")
        }
        settingsStore.lastSeenVersionCode = versionCode

        llUpdateNotice = findViewById(R.id.llUpdateNotice)
        findViewById<Button>(R.id.btnUpdateNoticeAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        currentVersionName = packageInfo.versionName ?: "0.0.0"
        currentVersionCode = versionCode.toInt()
        setupUpdateCheckerUi()
        UpdateChecker.checkOnLaunchIfDue(
            this,
            UpdateChecker.MALGEUL_MANIFEST_URL,
            UpdateChecker.PLATFORM_ANDROID,
            currentVersionName,
            currentVersionCode
        ) { decision, err ->
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                handleUpdateCheckResult(decision, err, manual = false)
            }
        }

        etServerUrl = findViewById(R.id.etServerUrl)
        etServerPort = findViewById(R.id.etServerPort)
        llAdvancedServer = findViewById(R.id.llAdvancedServer)
        tvServerUrlGuide = findViewById(R.id.tvServerUrlGuide)
        findViewById<Button>(R.id.btnAdvancedToggle).setOnClickListener {
            llAdvancedServer.visibility =
                if (llAdvancedServer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnTestConnection = findViewById(R.id.btnTestConnection)
        tvConnectionResult = findViewById(R.id.tvConnectionResult)
        rgModel = findViewById(R.id.rgModel)
        rbTurbo = findViewById(R.id.rbTurbo)
        rbRegular = findViewById(R.id.rbRegular)
        rbCohere = findViewById(R.id.rbCohere)
        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        tvLastSource = findViewById(R.id.tvLastSource)

        // 저장된 설정을 화면에 반영. 종전 전체 전사 URL이 저장돼
        // 있어도 정규화된 베이스 주소로 보여 준다 (v0.8.10). 기본
        // 입력은 호스트만, 포트는 고급 설정에 분리해 보여 준다
        // (v0.8.11) — 저장값에 기본과 다른 포트가 있으면 고급 설정에
        // 그 값이 그대로 반영된다.
        applyServerFieldsFromStored()
        refreshServerUrlGuide()

        // 첫 실행 안내 (v0.2.24): 서버 주소가 아직 없으면(신규 설치)
        // 설정부터 하도록 안내한다. 주소가 저장돼 있는 기존 사용자는
        // 이 분기를 타지 않는다.
        if (settingsStore.serverUrl.isBlank()) {
            Toast.makeText(
                this,
                getString(R.string.toast_set_server_first),
                Toast.LENGTH_LONG
            ).show()
            etServerUrl.requestFocus()
        }

        btnTestConnection.setOnClickListener { runConnectionTest() }

        when (settingsStore.model) {
            SettingsStore.MODEL_REGULAR -> rbRegular.isChecked = true
            SettingsStore.MODEL_COHERE -> rbCohere.isChecked = true
            else -> rbTurbo.isChecked = true
        }

        // UI 언어 선택 (v0.8.7): 누르면 즉시 저장하고 recreate로 적용한다.
        // 초기 반영 때도 리스너가 불리므로, 저장값과 같으면 아무것도 하지 않는다.
        val rgLanguage = findViewById<RadioGroup>(R.id.rgLanguage)
        when (settingsStore.uiLanguage) {
            AppLocale.LANG_EN -> findViewById<RadioButton>(R.id.rbLangEn).isChecked = true
            AppLocale.LANG_KO -> findViewById<RadioButton>(R.id.rbLangKo).isChecked = true
            else -> findViewById<RadioButton>(R.id.rbLangSystem).isChecked = true
        }
        rgLanguage.setOnCheckedChangeListener { _, checkedId ->
            val selected = when (checkedId) {
                R.id.rbLangEn -> AppLocale.LANG_EN
                R.id.rbLangKo -> AppLocale.LANG_KO
                else -> AppLocale.LANG_SYSTEM
            }
            if (selected != settingsStore.uiLanguage) {
                settingsStore.uiLanguage = selected
                recreate()
            }
        }

        // 자동 전송 토글은 누르는 즉시 저장한다 (별도 저장 버튼을 거치지 않음).
        val swAutoSend = findViewById<Switch>(R.id.swAutoSend)
        swAutoSend.isChecked = settingsStore.autoSend
        swAutoSend.setOnCheckedChangeListener { _, isChecked ->
            settingsStore.autoSend = isChecked
        }

        // 블루투스 마이크 토글도 즉시 저장한다. 켤 때 권한이 없으면 바로 요청한다 —
        // 권한이 없으면 라우터가 조용히 폰 마이크로 폴백하므로, 토글 상태 자체는 유지한다.
        val swBluetoothMic = findViewById<Switch>(R.id.swBluetoothMic)
        swBluetoothMic.isChecked = settingsStore.useBluetoothMic
        // v0.8.12: 토글 기본값이 켜짐이라 변경 리스너만으로는 첫 설치에서
        // 권한 요청이 영원히 안 나갔다 (2026-12-21 실기기 로그:
        // BLUETOOTH_CONNECT 권한 없음 — SCO 시도 없이 폰 마이크). 켜져
        // 있는데 권한이 없으면 설정 진입 시점에 요청한다.
        if (settingsStore.useBluetoothMic && !BluetoothAudioRouter.hasBluetoothPermission(this)) {
            requestPermissions(
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT),
                REQUEST_BT_PERMISSION
            )
        }
        swBluetoothMic.setOnCheckedChangeListener { _, isChecked ->
            settingsStore.useBluetoothMic = isChecked
            if (isChecked && !BluetoothAudioRouter.hasBluetoothPermission(this)) {
                requestPermissions(
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT),
                    REQUEST_BT_PERMISSION
                )
            }
        }

        // 플로팅 버튼 표시 on/off 스위치 (v0.2.26): 빠른 설정 타일을
        // 제거하면서 설정 화면으로 되돌렸다 (v0.2.23~v0.2.25에서는 타일이
        // 유일한 수단이었다). 누르는 즉시 저장하고, 접근성 서비스가 변경
        // 리스너로 실시간 반영한다. 값은 SettingsStore.overlayEnabled
        // 하나를 공유한다.
        val swOverlay = findViewById<Switch>(R.id.swOverlay)
        swOverlay.isChecked = settingsStore.overlayEnabled
        swOverlay.setOnCheckedChangeListener { _, isChecked ->
            settingsStore.overlayEnabled = isChecked
        }

        // 서버 공유 사용자 단어 (v1.0.1, 보드 157·162행): 서버가 단일 원본이다.
        btnRefreshWords = findViewById(R.id.btnRefreshWords)
        tvWordsStatus = findViewById(R.id.tvWordsStatus)
        llHintWords = findViewById(R.id.llHintWords)
        etHintWord = findViewById(R.id.etHintWord)
        btnAddHintWord = findViewById(R.id.btnAddHintWord)
        llWordCorrections = findViewById(R.id.llWordCorrections)
        etCorrectionFrom = findViewById(R.id.etCorrectionFrom)
        etCorrectionTo = findViewById(R.id.etCorrectionTo)
        btnAddCorrection = findViewById(R.id.btnAddCorrection)
        renderCustomWordsLists()
        btnRefreshWords.setOnClickListener { loadCustomWordsFromServer(force = true) }
        btnAddHintWord.setOnClickListener {
            val word = CustomWordsNormalizer.displayTerm(etHintWord.text.toString())
            if (word.isBlank()) {
                Toast.makeText(this, getString(R.string.toast_enter_word), Toast.LENGTH_SHORT).show()
            } else {
                val duplicate = CustomWordsNormalizer.findDuplicateHint(word, serverHintWords)
                if (duplicate != null) {
                    val message = getString(R.string.words_status_duplicate, duplicate)
                    showCustomWordsStatus(message, isError = true)
                    Toast.makeText(this, getString(R.string.toast_word_duplicate), Toast.LENGTH_SHORT).show()
                    highlightAndScrollToHint(duplicate)
                } else {
                    runCustomWordsMutation(
                        clearInputs = { etHintWord.text.clear() },
                        action = { apiClient.addHintWord(word) }
                    )
                }
            }
        }
        btnAddCorrection.setOnClickListener {
            val from = CustomWordsNormalizer.displayTerm(etCorrectionFrom.text.toString())
            val to = CustomWordsNormalizer.displayTerm(etCorrectionTo.text.toString())
            if (from.isBlank() || to.isBlank()) {
                Toast.makeText(this, getString(R.string.toast_enter_correction), Toast.LENGTH_SHORT).show()
            } else {
                val duplicate = CustomWordsNormalizer.findExactDuplicateCorrection(from, to, serverCorrections)
                if (duplicate != null) {
                    val message = getString(R.string.words_status_duplicate_correction, duplicate.from, duplicate.to)
                    showCustomWordsStatus(message, isError = true)
                    Toast.makeText(this, getString(R.string.toast_word_duplicate), Toast.LENGTH_SHORT).show()
                    highlightAndScrollToCorrection(duplicate)
                } else {
                    runCustomWordsMutation(
                        clearInputs = {
                            etCorrectionFrom.text.clear()
                            etCorrectionTo.text.clear()
                        },
                        action = { apiClient.addCorrection(from, to) }
                    )
                }
            }
        }
        loadCustomWordsFromServer(force = true)

        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            val url = etServerUrl.text.toString().trim()
            // 고급 설정 포트 (v0.8.11): 비어 있으면 기본 포트.
            // 범위 밖·숫자가 아닌 값은 ServerUrlPolicy가 MALFORMED로
            // 거부한다. 주소에 포트가 명시돼 있으면 그쪽이 우선한다.
            val portOverride = portOverrideFromField()
            // 주소 검증 (v0.2.24): 테일넷 주소가 아니면 저장 자체를
            // 거부한다. 거부 시에는 기존에 저장된 주소를 건드리지 않아,
            // 잘못 입력해도 동작 중인 설정이 깨지지 않는다.
            when (val validation = ServerUrlPolicy.validate(url, portOverride)) {
                is ServerUrlPolicy.Validation.Rejected -> {
                    Toast.makeText(
                        this,
                        AppLocale.problemString(this, validation.problem),
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ServerUrlPolicy.Validation.Ok -> {
                    // 저장하는 값은 정규화된 베이스 주소 하나뿐이다
                    // (v0.8.10) — 전사·health 경로는 앱이 파생한다.
                    // 화면은 호스트와 포트로 나눠 다시 채워, 저장값과
                    // 고급 설정이 어긋나지 않게 한다 (v0.8.11).
                    settingsStore.serverUrl = validation.baseUrl
                    etServerUrl.setText(ServerUrlPolicy.hostDisplay(validation))
                    etServerPort.setText(ServerUrlPolicy.portOf(validation).toString())
                    settingsStore.model =
                        when (rgModel.checkedRadioButtonId) {
                            R.id.rbRegular -> SettingsStore.MODEL_REGULAR
                            R.id.rbCohere -> SettingsStore.MODEL_COHERE
                            else -> SettingsStore.MODEL_TURBO
                        }
                    refreshServerUrlGuide()
                    loadCustomWordsFromServer(force = true)
                    Toast.makeText(this, getString(R.string.toast_settings_saved), Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<Button>(R.id.btnOpenAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnOpenOverlay).setOnClickListener {
            // 플로팅 버튼은 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)를 쓰므로
            // 이 권한이 필수는 아니지만, 안내 차원에서 설정 진입점을 둔다.
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnRequestMic).setOnClickListener {
            if (!hasMicPermission()) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC_PERMISSION)
            } else {
                Toast.makeText(this, getString(R.string.toast_mic_already_granted), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnShareLog).setOnClickListener {
            shareAppLog()
        }

        findViewById<Button>(R.id.btnShareAnchorDiagnostics).setOnClickListener {
            showAnchorDiagnosticsSendDialog()
        }

        // v0.8: 3탭 바인딩
        scrollHome = findViewById(R.id.scrollHome)
        scrollHistory = findViewById(R.id.scrollHistory)
        scrollSettings = findViewById(R.id.scrollSettings)
        chipHomeServer = findViewById(R.id.chipHomeServer)
        tvHomeServer = findViewById(R.id.tvHomeServer)
        tvHomeModel = findViewById(R.id.tvHomeModel)
        tvHomeLast = findViewById(R.id.tvHomeLast)
        tvHomeFloatingState = findViewById(R.id.tvHomeFloatingState)
        chipHomeQueue = findViewById(R.id.chipHomeQueue)
        llHomeRecent = findViewById(R.id.llHomeRecent)
        chipQueueCount = findViewById(R.id.chipQueueCount)
        llQueueList = findViewById(R.id.llQueueList)
        llHistoryList = findViewById(R.id.llHistoryList)
        findViewById<View>(R.id.tabBtnHome).setOnClickListener { selectTab(0) }
        findViewById<View>(R.id.tabBtnHistory).setOnClickListener { selectTab(1) }
        findViewById<View>(R.id.tabBtnSettings).setOnClickListener { selectTab(2) }
        selectTab(0)
        refreshHomeStatus()
        renderHistory(force = true)
    }

    // ---- v0.8: 탭 전환 ----

    private fun selectTab(index: Int) {
        currentTab = index
        if (!::scrollHome.isInitialized) return
        scrollHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        scrollHistory.visibility = if (index == 1) View.VISIBLE else View.GONE
        scrollSettings.visibility = if (index == 2) View.VISIBLE else View.GONE
        setTabState(R.id.tabPillHome, R.id.tabIconHome, R.id.tabLabelHome, index == 0)
        setTabState(R.id.tabPillHistory, R.id.tabIconHistory, R.id.tabLabelHistory, index == 1)
        setTabState(R.id.tabPillSettings, R.id.tabIconSettings, R.id.tabLabelSettings, index == 2)
        if (index == 0) refreshHomeStatus()
        if (index == 1) renderHistory(force = true)
        if (index == 2) loadCustomWordsFromServer(force = false)
    }

    private fun setTabState(pillId: Int, iconId: Int, labelId: Int, active: Boolean) {
        val pill = findViewById<FrameLayout>(pillId)
        val icon = findViewById<ImageView>(iconId)
        val label = findViewById<TextView>(labelId)
        if (active) {
            pill.setBackgroundResource(R.drawable.tab_pill_active)
        } else {
            pill.background = null
        }
        val color = ContextCompat.getColor(
            this,
            if (active) R.color.series_violet_deep else R.color.series_tab_inactive
        )
        icon.setColorFilter(color)
        label.setTextColor(color)
    }

    // ---- v0.8: 받아쓰기 탭(상태 홈) ----

    private fun modelLabel(model: String): String = when (model) {
        SettingsStore.MODEL_REGULAR -> "Large-v3"
        SettingsStore.MODEL_COHERE -> "Cohere Transcribe 2.0"
        else -> "Turbo"
    }

    /**
     * 화면 표시용 서버 주소 (v0.8.10): 저장값이 검증되면 정규화된
     * 베이스 주소를, 아니면 저장값 원문을 돌려준다. 종전 전체 전사
     * URL이 저장돼 있어도 화면에는 베이스만 보인다.
     */
    private fun displayServerUrl(): String {
        val stored = settingsStore.serverUrl
        val validation = ServerUrlPolicy.validate(stored)
        return if (validation is ServerUrlPolicy.Validation.Ok) {
            validation.baseUrl
        } else {
            stored
        }
    }

    /**
     * 설정 화면의 서버 입력칸들을 저장값으로 채운다 (v0.8.11).
     * 기본 입력에는 호스트만, 고급 설정에는 저장값의 포트를 보여
     * 줘 둘이 어긋나지 않게 한다. 저장값이 검증되지 않는 값이면
     * (미설정 포함) 기본 입력에 원문을, 포트에는 기본 포트를 둔다.
     */
    private fun applyServerFieldsFromStored() {
        val stored = settingsStore.serverUrl
        val validation = ServerUrlPolicy.validate(stored)
        if (validation is ServerUrlPolicy.Validation.Ok) {
            etServerUrl.setText(ServerUrlPolicy.hostDisplay(validation))
            etServerPort.setText(ServerUrlPolicy.portOf(validation).toString())
        } else {
            etServerUrl.setText(stored)
            etServerPort.setText(ServerUrlPolicy.DEFAULT_PORT.toString())
        }
    }

    /**
     * 고급 설정 포트 입력값을 portOverride로 해석한다 (v0.8.11).
     * 비어 있으면 null(기본 포트), 유효 범위 밖이면 null이 아닌
     * 범위 밖 값을 돌려줘 호출부가 거부하게 한다 — 해석 실패와
     * 미입력을 구분하기 위해 빈 입력만 null이다.
     */
    private fun portOverrideFromField(): Int? {
        val portText = etServerPort.text.toString().trim()
        if (portText.isEmpty()) return null
        return portText.toIntOrNull() ?: -1
    }

    private fun refreshHomeStatus() {
        if (!::chipHomeServer.isInitialized) return
        val url = displayServerUrl().trim()
        if (url.isBlank()) {
            chipHomeServer.text = getString(R.string.chip_server_unset)
            chipHomeServer.setBackgroundResource(R.drawable.chip_warn)
            chipHomeServer.setTextColor(ContextCompat.getColor(this, R.color.series_warn))
            tvHomeServer.text = getString(R.string.home_server_unset_detail)
        } else {
            chipHomeServer.text = getString(R.string.chip_server_set)
            chipHomeServer.setBackgroundResource(R.drawable.chip_violet)
            chipHomeServer.setTextColor(ContextCompat.getColor(this, R.color.series_violet_deep))
            tvHomeServer.text = getString(R.string.home_server_value, url)
        }
        tvHomeModel.text = getString(R.string.home_model_value, modelLabel(settingsStore.model))

        val entries = transcriptionStore.entries()
        val pending = entries.count {
            it.status == TranscriptionStore.Status.QUEUED ||
                it.status == TranscriptionStore.Status.PROCESSING
        }
        chipHomeQueue.text = getString(R.string.chip_queue_count, pending)
        val last = entries.firstOrNull {
            it.status == TranscriptionStore.Status.DONE ||
                it.status == TranscriptionStore.Status.FAILED
        }
        tvHomeLast.text = if (last == null) {
            getString(R.string.home_last_none)
        } else {
            val state = if (last.status == TranscriptionStore.Status.DONE) {
                getString(R.string.state_done)
            } else {
                getString(R.string.state_failed)
            }
            getString(R.string.home_last_format, formatTime(last.createdAtMs), state)
        }
        tvHomeFloatingState.text = when {
            !DictationAccessibilityService.isServiceAlive() ->
                getString(R.string.floating_off_a11y)
            pending > 0 -> getString(R.string.floating_busy, pending)
            else -> getString(R.string.floating_ready)
        }

        llHomeRecent.removeAllViews()
        val recent = entries.filter { it.status == TranscriptionStore.Status.DONE }.take(2)
        if (recent.isEmpty()) {
            llHomeRecent.addView(plainText(getString(R.string.empty_recent)))
        } else {
            for (entry in recent) {
                llHomeRecent.addView(recentRow(entry))
            }
        }
    }

    private fun recentRow(entry: TranscriptionStore.Entry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val body = TextView(this).apply {
            text = when {
                entry.discarded -> getString(R.string.discarded_text)
                entry.text.isNullOrBlank() -> getString(R.string.empty_result)
                else -> entry.text
            }
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink))
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val meta = TextView(this).apply {
            text = getString(
                R.string.entry_meta_format,
                formatTime(entry.createdAtMs), modelLabel(entry.model), entry.durationSec
            )
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink2))
            textSize = 12f
        }
        row.addView(body)
        row.addView(meta)
        return row
    }

    // ---- v0.8: 기록 탭 (전사 큐 + 히스토리) ----

    private fun renderHistory(force: Boolean = false) {
        if (!::llQueueList.isInitialized) return
        val entries = transcriptionStore.entries()
        val signature = entries.joinToString("|") { "${it.id}:${it.status}:${it.text?.length ?: 0}" }
        if (!force && signature == lastHistorySignature) return
        lastHistorySignature = signature

        val queue = entries.filter {
            it.status == TranscriptionStore.Status.QUEUED ||
                it.status == TranscriptionStore.Status.PROCESSING
        }
        val history = entries.filter {
            it.status == TranscriptionStore.Status.DONE ||
                it.status == TranscriptionStore.Status.FAILED
        }
        chipQueueCount.text = if (queue.isEmpty()) {
            getString(R.string.chip_no_pending)
        } else {
            getString(R.string.queue_chip_count, queue.size)
        }

        llQueueList.removeAllViews()
        if (queue.isEmpty()) {
            llQueueList.addView(plainText(getString(R.string.queue_empty)))
        } else {
            for (entry in queue) {
                llQueueList.addView(queueRow(entry))
            }
        }

        llHistoryList.removeAllViews()
        if (history.isEmpty()) {
            llHistoryList.addView(plainText(getString(R.string.empty_recent)))
        } else {
            for (entry in history) {
                llHistoryList.addView(historyRow(entry))
            }
        }
    }

    private fun queueRow(entry: TranscriptionStore.Entry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val title = TextView(this).apply {
            text = getString(
                R.string.queue_row_title, formatTime(entry.createdAtMs), entry.durationSec
            )
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val processing = entry.status == TranscriptionStore.Status.PROCESSING
        val chip = makeChip(
            if (processing) getString(R.string.chip_transcribing) else getString(R.string.chip_waiting),
            if (processing) R.drawable.chip_violet else R.drawable.chip_warn,
            if (processing) R.color.series_violet_deep else R.color.series_warn
        )
        row.addView(title)
        row.addView(chip)
        return row
    }

    private fun historyRow(entry: TranscriptionStore.Entry): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val failed = entry.status == TranscriptionStore.Status.FAILED
        val body = TextView(this).apply {
            text = when {
                failed -> getString(R.string.history_failed_title)
                entry.discarded -> getString(R.string.discarded_text)
                entry.text.isNullOrBlank() -> getString(R.string.empty_result)
                else -> entry.text
            }
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (failed) R.color.series_err else R.color.series_ink
                )
            )
            textSize = 14f
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        col.addView(body)
        if (failed && !entry.error.isNullOrBlank()) {
            val reason = TextView(this).apply {
                text = entry.error
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_err))
                textSize = 12f
            }
            col.addView(reason)
        }
        val meta = TextView(this).apply {
            text = getString(
                R.string.entry_meta_format,
                formatTime(entry.createdAtMs), modelLabel(entry.model), entry.durationSec
            )
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink2))
            textSize = 12f
        }
        col.addView(meta)
        if (failed && !entry.audioPath.isNullOrBlank()) {
            val retry = Button(this).apply {
                text = getString(R.string.btn_retry)
                setBackgroundResource(R.drawable.btn_ghost)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_violet_deep))
                setOnClickListener { onRetryClicked(entry.id) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(4)
            retry.layoutParams = lp
            col.addView(retry)
        }
        return col
    }

    private fun onRetryClicked(entryId: Long) {
        val queued = DictationAccessibilityService.requestRetry(entryId)
        if (queued) {
            Toast.makeText(this, getString(R.string.toast_retry_started), Toast.LENGTH_SHORT).show()
        } else {
            // 서비스가 꺼져 있으면 QUEUED로만 표시해 둔다 — 서비스가 켜질 때
            // 시작 복구가 오디오가 남아 있는 QUEUED 건을 다시 처리한다.
            transcriptionStore.update(
                entryId, TranscriptionStore.Status.QUEUED, error = null
            )
            Toast.makeText(
                this,
                getString(R.string.toast_retry_when_service_on),
                Toast.LENGTH_LONG
            ).show()
        }
        lastHistorySignature = ""
        renderHistory(force = true)
        refreshHomeStatus()
    }

    private fun makeChip(text: String, bgRes: Int, colorRes: Int): TextView {
        return TextView(this).apply {
            this.text = text
            setBackgroundResource(bgRes)
            setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(11), dp(4), dp(11), dp(4))
        }
    }

    private fun plainText(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink2))
            textSize = 13f
            setPadding(0, dp(6), 0, dp(6))
        }
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(ms))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * 서버 공유 사용자 단어 목록을 다시 그린다 (v1.0.1, 보드 157·162행).
     * 로컬에는 원본을 저장하지 않고, 서버 GET /api/v1/words 응답 스냅샷만 표시한다.
     */
    private fun renderCustomWordsLists() {
        if (!::llHintWords.isInitialized || !::llWordCorrections.isInitialized) return

        hintRowViews.clear()
        correctionRowViews.clear()
        llHintWords.removeAllViews()
        if (serverHintWords.isEmpty()) {
            llHintWords.addView(plainText(getString(R.string.hints_empty)))
        } else {
            for (word in serverHintWords) {
                val isHighlighted = highlightedHintWord == word
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    if (isHighlighted) {
                        setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.series_lav_soft))
                        setPadding(12, 6, 12, 6)
                    } else {
                        setPadding(0, 2, 0, 2)
                    }
                }
                val label = TextView(this).apply {
                    text = word
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink))
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                }
                val delete = Button(this).apply {
                    text = getString(R.string.btn_delete)
                    setBackgroundResource(R.drawable.btn_ghost)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_err))
                    isEnabled = !wordsSyncInFlight
                    setOnClickListener {
                        runCustomWordsMutation(
                            clearInputs = null,
                            action = { apiClient.deleteHintWord(word) }
                        )
                    }
                }
                row.addView(label)
                row.addView(delete)
                hintRowViews[word] = row
                llHintWords.addView(row)
            }
        }

        llWordCorrections.removeAllViews()
        if (serverCorrections.isEmpty()) {
            llWordCorrections.addView(plainText(getString(R.string.corrections_empty)))
        } else {
            for (pair in serverCorrections) {
                val key = "${pair.from}->${pair.to}"
                val isHighlighted = highlightedCorrectionKey == key
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    if (isHighlighted) {
                        setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.series_lav_soft))
                        setPadding(12, 6, 12, 6)
                    } else {
                        setPadding(0, 2, 0, 2)
                    }
                }
                val label = TextView(this).apply {
                    text = "${pair.from} → ${pair.to}"
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_ink))
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                }
                val delete = Button(this).apply {
                    text = getString(R.string.btn_delete)
                    setBackgroundResource(R.drawable.btn_ghost)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.series_err))
                    isEnabled = !wordsSyncInFlight
                    setOnClickListener {
                        runCustomWordsMutation(
                            clearInputs = null,
                            action = { apiClient.deleteCorrection(pair.from) }
                        )
                    }
                }
                row.addView(label)
                row.addView(delete)
                correctionRowViews["${pair.from}->${pair.to}"] = row
                llWordCorrections.addView(row)
            }
        }
    }

    private fun highlightAndScrollToHint(word: String) {
        clearHighlightRunnable?.let { highlightHandler.removeCallbacks(it) }
        highlightedHintWord = word
        highlightedCorrectionKey = null
        renderCustomWordsLists()
        hintRowViews[word]?.let { scrollSettingsToView(it) }
        val task = Runnable {
            if (highlightedHintWord == word) {
                highlightedHintWord = null
                renderCustomWordsLists()
            }
        }
        clearHighlightRunnable = task
        highlightHandler.postDelayed(task, 2200L)
    }

    private fun highlightAndScrollToCorrection(pair: WordCorrection) {
        val key = "${pair.from}->${pair.to}"
        clearHighlightRunnable?.let { highlightHandler.removeCallbacks(it) }
        highlightedHintWord = null
        highlightedCorrectionKey = key
        renderCustomWordsLists()
        correctionRowViews[key]?.let { scrollSettingsToView(it) }
        val task = Runnable {
            if (highlightedCorrectionKey == key) {
                highlightedCorrectionKey = null
                renderCustomWordsLists()
            }
        }
        clearHighlightRunnable = task
        highlightHandler.postDelayed(task, 2200L)
    }

    private fun scrollSettingsToView(target: View) {
        if (!::scrollSettings.isInitialized) return
        scrollSettings.post {
            val rect = android.graphics.Rect()
            target.getDrawingRect(rect)
            try {
                scrollSettings.offsetDescendantRectToMyCoords(target, rect)
                val targetY = (rect.top - scrollSettings.height / 3).coerceAtLeast(0)
                scrollSettings.smoothScrollTo(0, targetY)
            } catch (_: IllegalArgumentException) {
                // View detached before post executed; ignore safely.
            }
        }
    }

    private fun setCustomWordsBusy(busy: Boolean) {
        wordsSyncInFlight = busy
        if (!::btnRefreshWords.isInitialized) return
        btnRefreshWords.isEnabled = !busy
        btnAddHintWord.isEnabled = !busy
        btnAddCorrection.isEnabled = !busy
    }

    private fun showCustomWordsStatus(text: String, isError: Boolean) {
        if (!::tvWordsStatus.isInitialized) return
        tvWordsStatus.text = text
        tvWordsStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (isError) R.color.series_err else R.color.series_ink2
            )
        )
    }

    private fun applyCustomWordsFailure(result: CustomWordsResult, showToast: Boolean) {
        val message = when (result) {
            is CustomWordsResult.InvalidUrl -> AppLocale.problemString(this, result.problem)
            CustomWordsResult.NetworkError -> getString(R.string.words_status_offline)
            CustomWordsResult.EndpointMissing -> getString(R.string.words_status_endpoint_missing)
            is CustomWordsResult.ServerError -> {
                if (!result.message.isNullOrBlank()) {
                    getString(R.string.words_status_server_error_msg, result.code, result.message)
                } else {
                    getString(R.string.words_status_server_error, result.code)
                }
            }
            is CustomWordsResult.Success -> return
        }
        showCustomWordsStatus(message, isError = true)
        if (showToast) {
            Toast.makeText(
                this,
                if (result is CustomWordsResult.InvalidUrl) message
                else getString(R.string.toast_words_action_failed),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun loadCustomWordsFromServer(force: Boolean) {
        if (!::tvWordsStatus.isInitialized) return
        if (wordsSyncInFlight && !force) return
        if (wordsSyncInFlight) return
        val validation = ServerUrlPolicy.validate(settingsStore.serverUrl)
        if (validation is ServerUrlPolicy.Validation.Rejected) {
            serverHintWords = emptyList()
            serverCorrections = emptyList()
            renderCustomWordsLists()
            showCustomWordsStatus(AppLocale.problemString(this, validation.problem), isError = true)
            return
        }
        setCustomWordsBusy(true)
        renderCustomWordsLists()
        showCustomWordsStatus(getString(R.string.words_status_loading), isError = false)
        Thread {
            val result = try {
                runBlocking { apiClient.getWords(settingsStore.serverUrl) }
            } catch (e: Exception) {
                Log.w(TAG, "사용자 단어 목록 조회 예외", e)
                CustomWordsResult.NetworkError
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                setCustomWordsBusy(false)
                if (result is CustomWordsResult.Success) {
                    serverHintWords = result.data.hintWords
                    serverCorrections = result.data.corrections
                    val statusText = if (result.data.updatedAt.isNotBlank()) {
                        getString(R.string.words_status_synced_time, result.data.updatedAt)
                    } else {
                        getString(R.string.words_status_synced)
                    }
                    showCustomWordsStatus(statusText, isError = false)
                } else {
                    applyCustomWordsFailure(result, showToast = false)
                }
                renderCustomWordsLists()
            }
        }.start()
    }

    private fun runCustomWordsMutation(
        clearInputs: (() -> Unit)?,
        action: suspend () -> CustomWordsResult
    ) {
        if (wordsSyncInFlight) return
        setCustomWordsBusy(true)
        renderCustomWordsLists()
        showCustomWordsStatus(getString(R.string.words_status_loading), isError = false)
        Thread {
            val result = try {
                runBlocking { action() }
            } catch (e: Exception) {
                Log.w(TAG, "사용자 단어 변경 예외", e)
                CustomWordsResult.NetworkError
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                setCustomWordsBusy(false)
                if (result is CustomWordsResult.Success) {
                    clearInputs?.invoke()
                    // 추가/삭제 후 서버에서 최신 목록을 다시 불러온다 (단일 원본 보장).
                    loadCustomWordsFromServer(force = true)
                } else {
                    applyCustomWordsFailure(result, showToast = true)
                    renderCustomWordsLists()
                }
            }
        }.start()
    }

    /**
     * 서버 주소 안내 문구 (v0.8.11): 호스트만 넣어도 된다는 안내라
     * 주소 입력 방식이 바뀐 뒤로는 상시 표시한다 (v0.2.24~v0.8.10은
     * 주소가 비어 있을 때만 보였다).
     */
    private fun refreshServerUrlGuide() {
        tvServerUrlGuide.visibility = View.VISIBLE
    }

    /**
     * 연결 테스트 (v0.2.24): 입력칸의 주소(저장 전이어도 됨)로 서버의
     * GET /api/v1/health 응답을 확인하고, 실패 사유를 구분해 보여 준다.
     * 네트워크 호출은 백그라운드 스레드에서 하고 결과만 UI로 돌린다
     * (shareAppLog와 같은 방식).
     */
    private fun runConnectionTest() {
        // 고급 설정 포트까지 합쳐 정규화한 베이스로 테스트한다
        // (v0.8.11) — 검증에 실패하면 원문을 넘겨 checkHealth가 같은
        // 사유를 Invalid로 돌려주게 한다.
        val rawUrl = etServerUrl.text.toString().trim()
        val url = when (val v = ServerUrlPolicy.validate(rawUrl, portOverrideFromField())) {
            is ServerUrlPolicy.Validation.Ok -> v.baseUrl
            is ServerUrlPolicy.Validation.Rejected -> rawUrl
        }
        btnTestConnection.isEnabled = false
        tvConnectionResult.visibility = View.VISIBLE
        tvConnectionResult.text = getString(R.string.conn_checking)
        Thread {
            val result = try {
                runBlocking { apiClient.checkHealth(url) }
            } catch (e: Exception) {
                Log.w(TAG, "연결 테스트 예외", e)
                HealthResult.NetworkError
            }
            runOnUiThread {
                btnTestConnection.isEnabled = true
                tvConnectionResult.text = when (result) {
                    HealthResult.Ok ->
                        getString(R.string.conn_ok)
                    HealthResult.EndpointMissing ->
                        getString(R.string.conn_endpoint_missing)
                    is HealthResult.ServerError ->
                        getString(R.string.conn_server_error, result.code)
                    HealthResult.NetworkError ->
                        getString(R.string.conn_network_error)
                    is HealthResult.Invalid -> AppLocale.problemString(this, result.problem)
                }
            }
        }.start()
    }

    /**
     * 앱 로그 보내기 (v0.2.9): logcat에서 이 앱의 태그만 모아 파일로 저장하고
     * 공유 시트를 연다. (v0.8.6부터는 공유 시트 전에 보내는 곳 안내를
     * 먼저 띄운다 — showLogSendGuide 참조.) 2026-11-18 실측에서 설치 빌드가 logcat에 자기 로그를
     * 남기는지조차 adb 없이는 확인할 수 없었던 것이 계기 — 폰에서 바로
     * 로그를 뽑아 보낼 수 있게 한다. 앱은 자기 프로세스 로그만 읽을 수
     * 있으므로(READ_LOGS 권한 없음) 태그 필터로 자기 태그만 수집한다.
     * 파일은 앱 전용 외부 폴더(logs/)에 남겨, 공유가 취소돼도 파일이 남는다.
     */
    private fun shareAppLog() {
        Thread {
            var logFile: File? = null
            try {
                val process = Runtime.getRuntime().exec(
                    arrayOf(
                        "logcat", "-d", "-v", "time",
                        "DictationService:V", "BtAudioRouter:V", "AudioRecorder:V",
                        "AudioCompressor:V", "MainActivity:V", "*:S"
                    )
                )
                var logText = process.inputStream.bufferedReader().readText()
                process.waitFor()
                if (logText.isBlank()) {
                    logText = "(수집된 로그가 없습니다)"
                }
                if (logText.length > 200_000) {
                    logText = logText.substring(logText.length - 200_000)
                }
                // 설희 시리즈 공통 로그 형식 (2026-12-14 확정): 파일명
                // malgeul_log_YYYYMMDD_HHMM.txt, 첫머리에 앱·기기 정보 헤더,
                // 공유 제목 "[말글 로그]". 받는 쪽은 텔레그램이 1순위 —
                // 봇 토큰은 앱에 넣지 않고, 공유 시트에서 사용자가 직접
                // 골라 보내는 방식이다 (미설치 시 다른 앱으로 폴백).
                val now = Date()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(now)
                val dir = File(cacheDir, "logs")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "malgeul_log_$stamp.txt")
                val header = buildString {
                    appendLine("말글 로그")
                    appendLine("앱 버전: ${packageManager.getPackageInfo(packageName, 0).versionName}")
                    appendLine("기기: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("안드로이드: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine(
                        "생성 시각: " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)
                    )
                    appendLine("----")
                }
                file.writeText(header + logText)
                logFile = file
            } catch (e: Exception) {
                Log.w(TAG, "로그 수집 실패", e)
            }
            runOnUiThread {
                val file = logFile
                if (file == null) {
                    Toast.makeText(this, getString(R.string.toast_log_collect_failed), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                // v0.8.6: 공유 시트를 바로 띄우지 않고 보내는 곳 안내를
                // 먼저 보여 준다 (아래 showLogSendGuide 참조).
                showLogSendGuide(file)
            }
        }.start()
    }

    /**
     * 로그 보내기 안내 (v0.8.6): 공유 시트를 바로 띄우면 처음 쓰는
     * 사람이 텔레그램 봇 대화가 목록에 없어 보낼 곳을 모르는 문제가
     * 있어, 먼저 안내를 띄운다. 선택지 3개:
     * - [봇 열기]: Sulhee Log 봇 대화를 바로 연다. 봇 대화에서 Start를
     *   누르면 이후 공유 목록에 봇이 뜨므로, 처음 한 번은 이쪽이 먼저다.
     * - [GitHub 이슈]: 말글 저장소의 Issues 페이지를 연다.
     * - [공유하기]: 기존 공유 시트 (텔레그램 등).
     */
    private fun showLogSendGuide(file: File) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.log_guide_title))
            .setMessage(getString(R.string.log_guide_message))
            .setPositiveButton(getString(R.string.btn_share)) { _, _ -> launchLogShareSheet(file) }
            .setNeutralButton(getString(R.string.btn_open_bot)) { _, _ ->
                openExternalLink(
                    "https://t.me/sulhee_log_bot",
                    getString(R.string.toast_open_bot_failed)
                )
            }
            .setNegativeButton(getString(R.string.btn_github_issue)) { _, _ ->
                openExternalLink(
                    "https://github.com/organist1004/malgeul/issues",
                    getString(R.string.toast_open_issue_failed)
                )
            }
            .show()
    }

    /** 외부 링크(텔레그램 봇·GitHub)를 기본 브라우저/앱으로 연다. */
    private fun openExternalLink(url: String, failMessage: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Log.w(TAG, "외부 링크 열기 실패: $url", e)
            Toast.makeText(this, failMessage, Toast.LENGTH_SHORT).show()
        }
    }

    /** 로그 파일 공유 시트를 띄운다 (기존 동작 그대로). */
    private fun launchLogShareSheet(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                putExtra(Intent.EXTRA_SUBJECT, "[말글 로그]")
                // v0.8.6: 받는 곳(@sulhee_log_bot)을 문구에 명시한다.
                putExtra(
                    Intent.EXTRA_TEXT,
                    "[말글 로그] ${file.name} (받는 곳: @sulhee_log_bot)"
                )
                // v0.8.3에서 EXTRA_TEXT 제거를 테스트했으나, 없으면
                // 뮤즈 공유에서 텍스트마저 오지 않아 v0.8.4에서 복원.
                // 테스트 종결 — 로그 수신 정본은 텔레그램 봇.
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val telegram = Intent(send).setPackage("org.telegram.messenger")
            val chooser = Intent.createChooser(send, "[말글 로그] 보내기").apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(telegram))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // v0.8.2 수정: EXTRA_INITIAL_INTENTS로 들어간 인텐트에는
            // chooser의 FLAG_GRANT_READ_URI_PERMISSION 부여가 전파되지
            // 않아, 텔레그램이 FileProvider content URI를 열지 못하고
            // 첨부를 조용히 버린 채 텍스트만 보낸다 (폴더싱크 2.0.3
            // 실기기에서 동일 결함 확인). 명시적으로 권한을 부여한다.
            try {
                grantUriPermission(
                    "org.telegram.messenger", uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // 텔레그램 미설치 등 — 공유 시트 자체는 계속 띄운다.
            }
            startActivity(chooser)
        } catch (e: Exception) {
            Log.w(TAG, "로그 공유 실패", e)
            Toast.makeText(this, getString(R.string.toast_log_send_failed), Toast.LENGTH_SHORT).show()
        }
    }

    // 권한 상태 주기 갱신 (v0.2.12): 시스템 설정에서 옵션을 껐다 켜고
    // 돌아오면 onResume만으로는 표시가 안 따라오는 경우가 있어(설정
    // 화면이 같은 태스크 위에 겹쳐 뜨는 형태 등), 화면이 보이는 동안
    // 1초 간격으로 실제 상태를 다시 읽어 표시를 맞춘다.
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusRefreshRunnable = object : Runnable {
        override fun run() {
            refreshPermissionStatus()
            refreshUpdateNotice()
            refreshHomeStatus()
            renderHistory()
            statusHandler.postDelayed(this, 1000L)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
        refreshLastSource()
        refreshUpdateNotice()
        refreshHomeStatus()
        renderHistory(force = true)
        if (currentTab == 2) loadCustomWordsFromServer(force = false)
        statusHandler.removeCallbacks(statusRefreshRunnable)
        statusHandler.postDelayed(statusRefreshRunnable, 1000L)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusRefreshRunnable)
        super.onPause()
    }

    /**
     * 업데이트 후 안내 영역의 표시 여부 (v0.2.4).
     * 접근성이 설정에 등록돼 있는데 실제 서비스 연결이 죽어 있을 때만
     * 보인다 — 껐다 켜서 연결이 살아나면 다음 onResume에서 사라진다.
     */
    private fun refreshUpdateNotice() {
        if (!::llUpdateNotice.isInitialized) return
        val zombie = isAccessibilityServiceEnabled() &&
            !DictationAccessibilityService.isServiceAlive()
        llUpdateNotice.visibility = if (zombie) View.VISIBLE else View.GONE
    }


    /**
     * '앵커 기록 보내기' 3가지 전송 선택지 (v0.9.10 r2, 보드 136행 전 앱 표준).
     * 진단 로그는 화면에 표시하지 않고 백그라운드에 보관한 뒤, 버튼 탭 시
     * 공유 / 텔레그램 봇(@sulhee_log_bot) / 이메일 세 가지 중 선택해 보낸다.
     */
    private fun showAnchorDiagnosticsSendDialog() {
        val payload = buildAnchorDiagnosticsPayload()
        if (payload == null) {
            Toast.makeText(this, getString(R.string.toast_anchor_diagnostics_empty), Toast.LENGTH_SHORT).show()
            return
        }
        val items = arrayOf(
            getString(R.string.anchor_diagnostics_option_share),
            getString(R.string.anchor_diagnostics_option_telegram),
            getString(R.string.anchor_diagnostics_option_email)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.anchor_diagnostics_share_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> sendAnchorDiagnosticsViaShare(payload)
                    1 -> sendAnchorDiagnosticsViaTelegram(payload)
                    2 -> sendAnchorDiagnosticsViaEmail(payload)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildAnchorDiagnosticsPayload(): String? {
        val raw = settingsStore.anchorDiagnostics.trim()
        if (raw.isEmpty()) return null
        val pInfo = packageManager.getPackageInfo(packageName, 0)
        val vName = pInfo.versionName ?: "?"
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pInfo.versionCode.toLong()
        }
        return buildString {
            append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (Android ").append(Build.VERSION.RELEASE)
                .append(", SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            append("app: malgeul v").append(vName).append(" (").append(vCode).append(")\n")
            append("---\n")
            append(raw)
        }
    }

    private fun sendAnchorDiagnosticsViaShare(payload: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.anchor_diagnostics_share_subject, Build.MODEL))
            putExtra(Intent.EXTRA_TEXT, payload)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.anchor_diagnostics_share_title)))
    }

    private fun sendAnchorDiagnosticsViaTelegram(payload: String) {
        // 기존 앱 로그 전송(shareAppLog)과 동일하게 텔레그램 앱(@sulhee_log_bot)을 대상으로 전달.
        // 소스 내 하드코딩 봇 토큰은 없으며, 미설치 시 일반 공유 시트로 안전하게 폴백한다.
        val text = getString(R.string.anchor_diagnostics_share_subject, Build.MODEL) +
            " (받는 곳: @sulhee_log_bot)\n\n" + payload
        val tgIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage("org.telegram.messenger")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(tgIntent)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_anchor_diagnostics_telegram_fallback), Toast.LENGTH_SHORT).show()
            sendAnchorDiagnosticsViaShare(text)
        }
    }

    private fun sendAnchorDiagnosticsViaEmail(payload: String) {
        // 프로젝트 내 하드코딩된 수신자 메일 주소가 없으므로 빈 mailto: 작성기로 호출한다.
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.anchor_diagnostics_share_subject, Build.MODEL))
            putExtra(Intent.EXTRA_TEXT, payload)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_anchor_diagnostics_no_email_app), Toast.LENGTH_SHORT).show()
        }
    }

        /** 접근성 서비스가 녹음 시작 때 저장해 둔 마지막 마이크 소스를 보여준다 (v0.1.9). */
    private fun refreshLastSource() {
        tvLastSource.text = when (settingsStore.lastRecordingSource) {
            SettingsStore.SOURCE_BLUETOOTH -> getString(R.string.last_source_bluetooth)
            SettingsStore.SOURCE_PHONE -> getString(R.string.last_source_phone)
            else -> getString(R.string.last_source_none)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC_PERMISSION || requestCode == REQUEST_BT_PERMISSION) {
            refreshPermissionStatus()
        }
    }

    private fun refreshPermissionStatus() {
        val mic = if (hasMicPermission()) {
            getString(R.string.perm_allowed)
        } else {
            getString(R.string.perm_needed)
        }
        // 접근성은 등록값만으로 '켜짐'이라 하지 않는다 (v0.2.4): 등록은
        // 돼 있는데 서비스 인스턴스가 없으면 좀비 상태이므로, 실연결과
        // 구분해 표시하고 껐다 켜기를 안내한다 (2026-11-18 재원씨 지적).
        val accessibility = when {
            !isAccessibilityServiceEnabled() -> getString(R.string.a11y_off)
            DictationAccessibilityService.isServiceAlive() -> getString(R.string.a11y_on_connected)
            else -> getString(R.string.a11y_disconnected)
        }
        val overlay = if (Settings.canDrawOverlays(this)) {
            getString(R.string.perm_allowed)
        } else {
            getString(R.string.overlay_not_allowed)
        }
        val bluetooth = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            getString(R.string.bt_allowed_old_android)
        } else if (BluetoothAudioRouter.hasBluetoothPermission(this)) {
            getString(R.string.perm_allowed)
        } else {
            getString(R.string.bt_needed_fallback)
        }
        // 앱 스위치 상태도 함께 보여준다 (v0.2.13): 위쪽 스위치들은
        // 폰의 권한이 아니라 앱 자체의 선택이라, 스위치를 꺼도 권한
        // 표시(허용됨)는 그대로인 게 맞다 — 그런데 재원씨는 스위치를
        // 껐다 켜는 것으로 설정을 되살리는 운용을 하고 있어, 스위치
        // 상태가 아래 표시에도 눈에 보여야 바꾼 게 확인이 된다
        // (2026-11-19 재원씨 지적 — 종전 표시는 스위치와 무관하게
        // '허용됨'으로만 남아 "상태가 안 변한다"로 보였다).
        // 플로팅 버튼 표시는 설정 스위치 상태(overlayEnabled)를
        // 그대로 보여준다.
        val autoSendState = if (settingsStore.autoSend) {
            getString(R.string.state_on)
        } else {
            getString(R.string.state_off)
        }
        val btMicState = if (settingsStore.useBluetoothMic) {
            getString(R.string.state_on)
        } else {
            getString(R.string.state_off)
        }
        val floatingState = if (settingsStore.overlayEnabled) {
            getString(R.string.state_on)
        } else {
            getString(R.string.state_off)
        }
        tvPermissionStatus.text = getString(
            R.string.perm_status_format,
            mic, accessibility, overlay, bluetooth,
            autoSendState, btMicState, floatingState
        )
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun isAccessibilityServiceEnabled(): Boolean {
        // 1차 판정 (v0.2.12): 시스템 설정 원본(Settings.Secure)을 직접 읽는다.
        // AccessibilityManager의 활성화 목록은 기종에 따라 설정 토글이
        // 늦게 반영되는 경우가 있어, 껐는데도 '켜짐'으로 남는 표시가 생겼다
        // (2026-11-19 재원씨 지적). Secure 값은 토글 즉시 바뀐다.
        try {
            if (Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                return false
            }
            val enabled = Settings.Secure.getString(
                contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            val fullName = DictationAccessibilityService::class.java.name
            val shortName = "." + DictationAccessibilityService::class.java.simpleName
            // Secure를 읽었으면 그 결과가 최종이다 (목록에 없으면 꺼짐).
            return enabled.split(':').any { entry ->
                val parts = entry.split('/', limit = 2)
                parts.size == 2 && parts[0] == packageName &&
                    (parts[1] == fullName || parts[1] == shortName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "접근성 Secure 판정 실패 — 매니저 목록으로 폴백", e)
        }
        // 폴백: 매니저 목록.
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices =
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val targetClassName = DictationAccessibilityService::class.java.name
        return enabledServices.any { info ->
            val serviceInfo = info.resolveInfo.serviceInfo
            serviceInfo.packageName == packageName && serviceInfo.name == targetClassName
        }
    }

    private fun setupUpdateCheckerUi() {
        llReleaseBanner = findViewById(R.id.llReleaseBanner)
        tvReleaseBannerTitle = findViewById(R.id.tvReleaseBannerTitle)
        tvReleaseBannerSummary = findViewById(R.id.tvReleaseBannerSummary)
        btnReleaseUpdateNow = findViewById(R.id.btnReleaseUpdateNow)
        btnReleaseNotes = findViewById(R.id.btnReleaseNotes)
        btnReleaseDismiss = findViewById(R.id.btnReleaseDismiss)
        btnCheckUpdates = findViewById(R.id.btnCheckUpdates)
        tvUpdateCheckStatus = findViewById(R.id.tvUpdateCheckStatus)

        btnReleaseUpdateNow.setOnClickListener {
            activeUpdateDecision?.downloadUrl?.takeIf { it.isNotEmpty() }?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
        btnReleaseNotes.setOnClickListener {
            activeUpdateDecision?.notesUrl?.takeIf { it.isNotEmpty() }?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
        btnReleaseDismiss.setOnClickListener {
            activeUpdateDecision?.let { d ->
                UpdateChecker.markSeen(this, d.noticeId, d.platformBuild)
            }
            activeUpdateDecision = null
            llReleaseBanner.visibility = View.GONE
        }
        btnCheckUpdates.setOnClickListener {
            btnCheckUpdates.isEnabled = false
            tvUpdateCheckStatus.visibility = View.VISIBLE
            tvUpdateCheckStatus.text = getString(R.string.update_checking)
            UpdateChecker.checkNow(
                this,
                UpdateChecker.MALGEUL_MANIFEST_URL,
                UpdateChecker.PLATFORM_ANDROID,
                currentVersionName,
                currentVersionCode
            ) { decision, err ->
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    btnCheckUpdates.isEnabled = true
                    handleUpdateCheckResult(decision, err, manual = true)
                }
            }
        }
    }

    private fun handleUpdateCheckResult(
        decision: UpdateManifest.UpdateDecision?,
        error: Exception?,
        manual: Boolean
    ) {
        if (error != null || decision == null) {
            Log.w(TAG, "업데이트 확인 실패", error)
            if (manual) {
                tvUpdateCheckStatus.visibility = View.VISIBLE
                tvUpdateCheckStatus.text = getString(R.string.update_check_failed)
            }
            return
        }
        if (decision.shouldShow) {
            activeUpdateDecision = decision
            val isKo = resources.configuration.locales[0].language == "ko"
            val badge = getString(
                if (decision.isUrgent) R.string.update_urgent_badge
                else R.string.update_available_badge
            )
            val titleText = decision.title(isKo).ifEmpty { "v${decision.latestVersion}" }
            tvReleaseBannerTitle.text = "$badge $titleText"
            tvReleaseBannerSummary.text = decision.summary(isKo)
            tvReleaseBannerTitle.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (decision.isUrgent) R.color.series_err else R.color.series_ink
                )
            )
            btnReleaseNotes.visibility =
                if (decision.notesUrl.isNotEmpty()) View.VISIBLE else View.GONE
            btnReleaseUpdateNow.visibility =
                if (decision.downloadUrl.isNotEmpty()) View.VISIBLE else View.GONE
            llReleaseBanner.visibility = View.VISIBLE
            if (manual) {
                tvUpdateCheckStatus.visibility = View.VISIBLE
                tvUpdateCheckStatus.text = getString(
                    if (decision.isUrgent) R.string.update_urgent_status
                    else R.string.update_available_status,
                    decision.latestVersion
                )
                selectTab(0)
            }
        } else {
            // 최신 버전(up_to_date)이거나 만료(expired)·이미 본 공지면 배너 즉시 소멸.
            activeUpdateDecision = null
            llReleaseBanner.visibility = View.GONE
            if (manual) {
                tvUpdateCheckStatus.visibility = View.VISIBLE
                tvUpdateCheckStatus.text = getString(R.string.update_up_to_date)
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val REQUEST_MIC_PERMISSION = 1001
        private const val REQUEST_BT_PERMISSION = 1002
    }
}
