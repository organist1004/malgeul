package com.jaewon.malgeul

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 서버 URL 정책 (v0.2.24, 공개배포 설계메모 '문제 1').
 *
 * 말글 서버는 사용자 본인의 Tailscale 망(테일넷) 안에서만 돈다. 테일넷
 * 안은 WireGuard로 암호화돼 있어 평문 HTTP를 허용하되, 그 허용은
 * 테일넷 주소로만 한정한다. network-security-config는 CIDR 표기를
 * 못 쓰므로 플랫폼 설정은 base 허용으로 두고, 실제 차단은 이 정책이
 * 담당한다 — 저장 시점(MainActivity)과 요청 직전(WhisperApiClient)
 * 양쪽에서 검증해, 검증되지 않은 주소로는 어떤 요청도 나가지 않는다.
 *
 * 허용 주소:
 * - 테일넷 대역 IPv4: 100.64.0.0/10 (100.64.0.0 ~ 100.127.255.255)
 * - MagicDNS 이름: *.ts.net 의 하위 도메인
 *
 * 이 클래스는 안드로이드 API에 의존하지 않는다(OkHttp만 사용) —
 * JVM 단위 검증으로 규칙을 확인할 수 있게 하기 위해서다.
 */
object ServerUrlPolicy {

    enum class Problem {
        /** 주소가 비어 있음 (아직 설정 안 됨) */
        EMPTY,

        /** URL로 해석할 수 없음 */
        MALFORMED,

        /** 형식은 맞지만 테일넷 주소가 아님 */
        NOT_TAILNET
    }

    sealed class Validation {
        /**
         * 검증 통과. [baseUrl]은 정규화된 **서버 베이스 주소**
         * (예: "http://100.64.0.1:8000/"), [baseHttpUrl]은 그 파싱
         * 결과다. 전사·연결 테스트(health) 주소는 모두 이 베이스에서
         * 파생된다 (v0.8.10).
         */
        data class Ok(val baseUrl: String, val baseHttpUrl: HttpUrl) : Validation()

        data class Rejected(val problem: Problem) : Validation()
    }

    /**
     * 사용자가 입력한 서버 주소를 검증하고 베이스 주소로 정규화한다 —
     * URL 해석의 유일한 정규화 지점 (v0.8.10).
     *
     * 설정에 넣는 값은 베이스 주소 하나다 (예: http://100.64.0.1:8000).
     * 전사 경로(/api/v1/transcribe)와 health 경로(/api/v1/health)는
     * 앱이 베이스에서 파생하므로, 연결 테스트가 보는 주소와 실제
     * 전사가 가는 주소가 어긋날 수 없다. 종전에는 전사 엔드포인트
     * 전체 URL을 설정에 넣는 방식이라, 호스트:포트만 넣으면 연결
     * 테스트는 통과하는데 전사는 "POST /"가 돼 실패하는 비대칭이
     * 있었다.
     *
     * 포트 규칙 (v0.8.11): 말글 서버 래퍼는 기본 포트 [DEFAULT_PORT]
     * (8000)에서 듣고 설치 패키지도 그 포트로 설치하므로, 입력에
     * 포트가 없으면 8000을 기본으로 붙인다 — 사용자는 IP(호스트)만
     * 넣어도 연결된다. 입력에 포트가 명시돼 있으면 그 포트를 그대로
     * 존중한다 (다른 포트로 설치한 서버 대응). 설정 화면의 고급 설정
     * 포트는 [validate]의 portOverride로 들어오며, 명시 포트가 있는
     * 입력이 항상 우선한다.
     *
     * 정규화 규칙:
     * - 스킴이 없으면 http://를 붙여 해석한다 (주소만 옮겨 적는 경우 대응).
     * - 경로에 종전 엔드포인트 경로가 붙어 있으면 베이스로 환원한다:
     *   /api/v1/transcribe, /api/v1/health, /api/v1, /api 로 끝나는
     *   부분은 떼어 낸다 — 전체 전사 URL을 저장해 둔 기존 사용자가
     *   업데이트 후에도 재입력 없이 그대로 전사된다.
     * - 끝의 슬래시는 제거한다 (베이스 뒤에 붙어 있어도 없어도 같다).
     * - 그 밖의 경로는 베이스의 경로 접두사로 보고 그대로 둔다 —
     *   전사·health 경로는 그 뒤에 붙는다.
     * - 쿼리·프래그먼트는 버린다.
     */
    fun validate(raw: String): Validation = validate(raw, null)

    /**
     * [validate]에 고급 설정 포트([portOverride])를 함께 적용한다.
     * 입력 자체에 포트가 명시돼 있으면 그 포트가 우선하고,
     * 없을 때만 portOverride가 쓰이며, 그것도 없으면 [DEFAULT_PORT]가
     * 붙는다. portOverride가 유효 범위(1~65535) 밖이면 MALFORMED다.
     */
    fun validate(raw: String, portOverride: Int?): Validation {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Validation.Rejected(Problem.EMPTY)
        if (portOverride != null && portOverride !in 1..65535) {
            return Validation.Rejected(Problem.MALFORMED)
        }
        val candidate = if (trimmed.contains("://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
        val httpUrl = candidate.toHttpUrlOrNull()
            ?: return Validation.Rejected(Problem.MALFORMED)
        if (!isTailnetHost(httpUrl.host)) {
            return Validation.Rejected(Problem.NOT_TAILNET)
        }
        val builder = httpUrl.newBuilder()
            // OkHttp는 빈 경로를 받지 않으므로 루트 베이스는 "/"로 둔다.
            .encodedPath(basePath(httpUrl.encodedPath).ifEmpty { "/" })
            .query(null)
            .fragment(null)
        if (!hasExplicitPort(candidate)) {
            builder.port(portOverride ?: DEFAULT_PORT)
        }
        val normalized = builder.build()
        return Validation.Ok(normalized.toString(), normalized)
    }

    /**
     * 입력 문자열의 authority에 포트가 명시돼 있는지 판정한다.
     * OkHttp의 HttpUrl.port는 스킴 기본 포트와 구분해 주지 않으므로
     * 원문에서 직접 확인한다. (테일넷 호스트는 IPv4·이름뿐이라
     * authority의 ':'는 포트 구분자뿐이다.)
     */
    private fun hasExplicitPort(candidate: String): Boolean {
        val schemeEnd = candidate.indexOf("://")
        if (schemeEnd < 0) return false
        val authority = candidate.substring(schemeEnd + 3)
            .takeWhile { it != '/' && it != '?' && it != '#' }
        return authority.substringAfterLast('@').contains(':')
    }

    /** 검증된 베이스의 포트 — 설정 화면 고급 설정 표시용. */
    fun portOf(ok: Validation.Ok): Int = ok.baseHttpUrl.port

    /**
     * 검증된 베이스에서 포트를 뺀 표시 문자열 — 설정 화면의 기본
     * 입력(호스트 중심)에 보여 줄 형태다. 포트는 고급 설정이 따로
     * 보여 주므로, 여기서까지 중복 표시하지 않는다. 루트 베이스의
     * 끝 슬래시는 표시에서만 뗀다.
     */
    fun hostDisplay(ok: Validation.Ok): String {
        val url = ok.baseHttpUrl
        val schemeDefaultPort = if (url.isHttps) 443 else 80
        val noPort = url.newBuilder().port(schemeDefaultPort).build().toString()
        return if (url.encodedPath == "/") noPort.removeSuffix("/") else noPort
    }

    /**
     * 입력 경로를 베이스 경로로 환원한다 ([validate] 참조).
     * 종전 엔드포인트 경로 접미사는 떼어 내고, 그 앞부분(경로 접두사)은
     * 남긴다. 경로가 없거나 "/"뿐이면 빈 문자열(루트 베이스)이다.
     */
    private fun basePath(rawPath: String): String {
        var path = rawPath.trimEnd('/')
        for (suffix in ENDPOINT_SUFFIXES) {
            if (path == suffix) {
                path = ""
                break
            }
            if (path.endsWith(suffix)) {
                path = path.removeSuffix(suffix).trimEnd('/')
                break
            }
        }
        return path
    }

    /** 호스트가 테일넷 대역 IP이거나 *.ts.net 이름인지 판정한다. */
    fun isTailnetHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isEmpty()) return false
        val ipv4 = parseIpv4(h)
        if (ipv4 != null) {
            // 100.64.0.0/10: 첫 옥텟 100, 둘째 옥텟 64~127.
            return ipv4[0] == 100 && ipv4[1] in 64..127
        }
        // 숫자로 시작하는 호스트가 IPv4로 해석되지 않으면 주소로 취급하지 않는다
        // (예: "100.999.1.1" 같은 오타를 도메인 이름으로 통과시키지 않기 위해).
        if (h[0].isDigit()) return false
        // MagicDNS: ts.net 자체가 아니라 그 하위 도메인만 허용한다
        // ("foo.ts.net.evil.com" 같은 접미사 위장은 endsWith만으로 걸러진다).
        return h.length > TS_NET_SUFFIX.length && h.endsWith(TS_NET_SUFFIX)
    }

    /**
     * 검증이 끝난 베이스에서 전사 엔드포인트 URL을 파생한다.
     * [validate]와 같은 정규화를 거친 결과만 받으므로, 연결 테스트와
     * 전사가 주소 해석을 공유한다 (v0.8.10).
     */
    fun transcribeUrl(ok: Validation.Ok): String =
        derive(ok, TRANSCRIBE_PATH)

    /** 검증이 끝난 베이스에서 연결 테스트용 health URL을 파생한다. */
    fun healthUrl(ok: Validation.Ok): String =
        derive(ok, HEALTH_PATH)

    /** 검증이 끝난 베이스에서 서버 공유 단어 API(/api/v1/words) URL을 파생한다. */
    fun wordsUrl(ok: Validation.Ok): String =
        derive(ok, WORDS_PATH)

    /**
     * 검증이 끝난 베이스에서 단어 삭제용 URL을 만든다.
     * 한글·공백·특수문자가 안전하게 퍼센트 인코딩되도록 OkHttp 쿼리 빌더를 사용한다.
     */
    fun wordsDeleteUrl(
        ok: Validation.Ok,
        from: String? = null,
        hintWord: String? = null
    ): String? {
        val cleanFrom = from?.trim()?.takeIf { it.isNotEmpty() }
        val cleanHint = hintWord?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanFrom == null && cleanHint == null) return null
        val base = ok.baseHttpUrl.encodedPath.trimEnd('/')
        val builder = ok.baseHttpUrl.newBuilder()
            .encodedPath(base + WORDS_PATH)
            .query(null)
            .fragment(null)
        if (cleanFrom != null) builder.addQueryParameter("from", cleanFrom)
        if (cleanHint != null) builder.addQueryParameter("hint_word", cleanHint)
        return builder.build().toString()
    }

    /**
     * 입력 주소에서 전사 엔드포인트 URL을 만든다 ([validate]의 정규화
     * 결과에서 파생). 검증되지 않은 주소면 null.
     */
    fun transcribeUrl(serverUrl: String): String? {
        val result = validate(serverUrl)
        if (result !is Validation.Ok) return null
        return transcribeUrl(result)
    }

    /**
     * 입력 주소에서 연결 테스트용 health URL을 만든다 ([validate]의
     * 정규화 결과에서 파생). 검증되지 않은 주소면 null.
     */
    fun healthUrl(serverUrl: String): String? {
        val result = validate(serverUrl)
        if (result !is Validation.Ok) return null
        return healthUrl(result)
    }

    /** 입력 주소에서 서버 공유 단어 API(/api/v1/words) URL을 만든다. */
    fun wordsUrl(serverUrl: String): String? {
        val result = validate(serverUrl)
        if (result !is Validation.Ok) return null
        return wordsUrl(result)
    }

    /** 베이스 경로 접두사 뒤에 엔드포인트 경로를 붙인다. */
    private fun derive(ok: Validation.Ok, endpointPath: String): String {
        val base = ok.baseHttpUrl.encodedPath.trimEnd('/')
        return ok.baseHttpUrl.newBuilder()
            .encodedPath(base + endpointPath)
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    /**
     * 검증 실패 사유를 사용자에게 보여 줄 문구로 바꾼다 (한국어 기준 문구).
     * 앱 UI는 v0.8.7부터 이 문구를 직접 쓰지 않고, [Problem]을 문자열
     * 리소스로 해석해 UI 언어에 맞춘다 (AppLocale.problemString).
     * 이 함수는 JVM 단위 검증과 기준 문구 확인용으로 남겨 둔다.
     */
    fun problemMessage(problem: Problem): String = when (problem) {
        Problem.EMPTY ->
            "서버 주소가 설정되지 않았습니다. 말글 설정에서 서버 주소를 입력해 주세요."
        Problem.MALFORMED ->
            "서버 주소 형식이 올바르지 않습니다. 예: 100.64.0.1"
        Problem.NOT_TAILNET ->
            "테일넷 주소만 사용할 수 있습니다. 서버 컴퓨터의 Tailscale 주소" +
                "(100.64~100.127 대역 IP)나 *.ts.net 이름을 입력해 주세요."
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }

    /** 말글 서버 래퍼의 기본 포트 (v0.8.11) — 설치 패키지도 이 포트로 설치한다. */
    const val DEFAULT_PORT = 8000

    private const val TS_NET_SUFFIX = ".ts.net"
    private const val API_BASE_PATH = "/api/v1"
    private const val TRANSCRIBE_PATH = "/api/v1/transcribe"
    private const val HEALTH_PATH = "/api/v1/health"
    private const val WORDS_PATH = "/api/v1/words"

    /** 베이스로 환원할 때 떼어 낼 종전 엔드포인트 경로 접미사 (긴 것부터). */
    private val ENDPOINT_SUFFIXES =
        listOf(TRANSCRIBE_PATH, HEALTH_PATH, WORDS_PATH, API_BASE_PATH, "/api")
}
