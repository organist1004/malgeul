package com.jaewon.malgeul

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * UI 언어 해석 (v0.8.7, 2026-12-17 재원씨 확정 정책).
 *
 * - 기본 언어는 영어다.
 * - 시스템 언어가 한국어면 한국어로 표시하고, 그 외 언어 환경에서는 영어로 표시한다.
 * - 설정 탭에서 사용자가 시스템 기본값 / English / 한국어를 직접 고를 수 있고,
 *   수동 선택이 시스템 판정을 덮는다. 선택은 SettingsStore에 저장된다.
 * - 그 밖의 언어는 이번 범위에 넣지 않는다 (후원 순으로 나중에 추가).
 *
 * 적용 방식은 표준 리소스 방식이다: values/ = 영어(기본), values-ko/ = 한국어.
 * Activity·Service는 [wrap]으로 감싼 컨텍스트를 attachBaseContext에 넣어
 * 리소스 해석 로케일을 실제 적용 언어로 고정한다. 서비스처럼 attach 이후에도
 * 최신 선택을 반영해야 하는 곳은 호출 시점에 [wrap]을 새로 만들어 쓴다.
 */
object AppLocale {

    const val LANG_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_KO = "ko"

    /** 사용자가 고른 언어 값 (SettingsStore.uiLanguage). 기본은 시스템 기본값. */
    fun preference(context: Context): String = SettingsStore(context).uiLanguage

    /**
     * 실제 적용 언어 코드("en" 또는 "ko").
     * 해석 순서: 수동 선택 > 시스템 로케일(한국어면 ko) > 영어.
     */
    fun effectiveLanguage(context: Context): String =
        when (preference(context)) {
            LANG_EN -> LANG_EN
            LANG_KO -> LANG_KO
            else -> if (systemLanguage() == LANG_KO) LANG_KO else LANG_EN
        }

    /** 시스템 로케일의 언어 코드. 앱 컨텍스트가 아니라 시스템 리소스 기준으로 읽는다. */
    private fun systemLanguage(): String {
        val locales = Resources.getSystem().configuration.locales
        return if (locales.isEmpty) LANG_EN else locales[0].language
    }

    fun effectiveLocale(context: Context): Locale = Locale(effectiveLanguage(context))

    /** 컨텍스트의 리소스 해석 로케일을 실제 적용 언어로 고정한 새 컨텍스트. */
    fun wrap(context: Context): Context {
        val locale = effectiveLocale(context)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }

    /** 서버 주소 검증 실패 사유를 적용 언어의 문구로 바꾼다. */
    fun problemString(context: Context, problem: ServerUrlPolicy.Problem): String {
        val resId = when (problem) {
            ServerUrlPolicy.Problem.EMPTY -> R.string.url_problem_empty
            ServerUrlPolicy.Problem.MALFORMED -> R.string.url_problem_malformed
            ServerUrlPolicy.Problem.NOT_TAILNET -> R.string.url_problem_not_tailnet
        }
        return wrap(context).getString(resId)
    }
}
