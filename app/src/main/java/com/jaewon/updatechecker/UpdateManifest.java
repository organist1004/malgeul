package com.jaewon.updatechecker;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reusable static update & notice manifest parser and evaluator (v1 spec).
 *
 * Zero Android or third-party dependencies so the same package can be dropped
 * into FolderSync (마중배웅), Malgeul, ProofSort, or any JVM/Android app.
 *
 * Supported schema:
 * {
 *   "notice_id": "2026-12-27-v2.3.0",
 *   "type": "release" | "notice",
 *   "expires_at": "2027-01-31T00:00:00Z" (optional),
 *   "severity": "normal" | "urgent",
 *   "title_ko": "...",
 *   "title_en": "...",
 *   "summary_ko": "...",
 *   "summary_en": "...",
 *   "notes_url": "https://organist.kr/...",
 *   "platforms": {
 *     "android": {
 *       "latest_version": "2.3.0",
 *       "latest_build": 37,
 *       "min_safe_version": "2.2.17",
 *       "download_url": "https://...",
 *       "sha256": "..."
 *     }
 *   }
 * }
 */
public final class UpdateManifest {

    public static final String TYPE_RELEASE = "release";
    public static final String TYPE_NOTICE = "notice";
    public static final String SEVERITY_NORMAL = "normal";
    public static final String SEVERITY_URGENT = "urgent";

    public final String noticeId;
    public final String type;
    public final String expiresAt;
    public final String severity;
    public final String titleKo;
    public final String titleEn;
    public final String summaryKo;
    public final String summaryEn;
    public final String notesUrl;
    public final Map<String, PlatformEntry> platforms;

    public UpdateManifest(String noticeId, String type, String expiresAt, String severity,
                          String titleKo, String titleEn, String summaryKo, String summaryEn,
                          String notesUrl, Map<String, PlatformEntry> platforms) {
        this.noticeId = nullToEmpty(noticeId);
        this.type = (type == null || type.isEmpty()) ? TYPE_RELEASE : type.toLowerCase(Locale.US);
        this.expiresAt = (expiresAt == null || expiresAt.isEmpty()) ? null : expiresAt;
        this.severity = SEVERITY_URGENT.equalsIgnoreCase(severity) ? SEVERITY_URGENT : SEVERITY_NORMAL;
        this.titleKo = nullToEmpty(titleKo);
        this.titleEn = nullToEmpty(titleEn);
        this.summaryKo = nullToEmpty(summaryKo);
        this.summaryEn = nullToEmpty(summaryEn);
        this.notesUrl = nullToEmpty(notesUrl);
        this.platforms = platforms != null ? platforms : new LinkedHashMap<>();
    }

    public static final class PlatformEntry {
        public final String latestVersion;
        public final int latestBuild;
        public final String minSafeVersion;
        public final String downloadUrl;
        public final String sha256;

        public PlatformEntry(String latestVersion, int latestBuild, String minSafeVersion,
                             String downloadUrl, String sha256) {
            this.latestVersion = nullToEmpty(latestVersion);
            this.latestBuild = latestBuild;
            this.minSafeVersion = (minSafeVersion == null || minSafeVersion.isEmpty()) ? null : minSafeVersion;
            this.downloadUrl = nullToEmpty(downloadUrl);
            this.sha256 = nullToEmpty(sha256);
        }
    }

    public static final class UpdateDecision {
        public final boolean shouldShow;
        public final String reason;
        public final String effectiveSeverity;
        public final boolean escalatedToUrgent;
        public final String noticeId;
        public final int platformBuild;
        public final String titleKo;
        public final String titleEn;
        public final String summaryKo;
        public final String summaryEn;
        public final String notesUrl;
        public final String downloadUrl;
        public final String sha256;
        public final String latestVersion;

        UpdateDecision(boolean shouldShow, String reason, String effectiveSeverity,
                       boolean escalatedToUrgent, UpdateManifest m, PlatformEntry p) {
            this.shouldShow = shouldShow;
            this.reason = reason;
            this.effectiveSeverity = effectiveSeverity;
            this.escalatedToUrgent = escalatedToUrgent;
            this.noticeId = m.noticeId;
            this.platformBuild = p != null ? p.latestBuild : 0;
            this.titleKo = m.titleKo;
            this.titleEn = m.titleEn;
            this.summaryKo = m.summaryKo;
            this.summaryEn = m.summaryEn;
            this.notesUrl = m.notesUrl;
            this.downloadUrl = p != null ? p.downloadUrl : "";
            this.sha256 = p != null ? p.sha256 : "";
            this.latestVersion = p != null ? p.latestVersion : "";
        }

        public String title(boolean korean) {
            if (korean) return !titleKo.isEmpty() ? titleKo : titleEn;
            return !titleEn.isEmpty() ? titleEn : titleKo;
        }

        public String summary(boolean korean) {
            if (korean) return !summaryKo.isEmpty() ? summaryKo : summaryEn;
            return !summaryEn.isEmpty() ? summaryEn : summaryKo;
        }

        public boolean isUrgent() {
            return SEVERITY_URGENT.equals(effectiveSeverity);
        }
    }

    public PlatformEntry platform(String platformKey) {
        return platforms.get(platformKey);
    }

    public boolean isExpired(Instant now) {
        if (expiresAt == null || expiresAt.isEmpty()) return false;
        try {
            Instant exp = Instant.parse(expiresAt);
            return !now.isBefore(exp);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Evaluate display rules against current app version/build:
     *  1. Already seen (notice_id, platform_build) -> hide.
     *  2. Expired (expires_at <= now) -> hide.
     *  3. For "release", current >= (latest_version, latest_build) -> hide immediately.
     *  4. If min_safe_version present and current < min_safe_version -> force urgent UX.
     */
    public UpdateDecision evaluate(String platformKey, String currentVersion,
                                   int currentBuild, boolean alreadySeen, Instant now) {
        PlatformEntry p = platform(platformKey);
        if (p == null) {
            return new UpdateDecision(false, "no_platform", severity, false, this, null);
        }

        boolean urgentEscalated = false;
        String effSeverity = severity;
        if (p.minSafeVersion != null && compareSemver(currentVersion, p.minSafeVersion) < 0) {
            effSeverity = SEVERITY_URGENT;
            urgentEscalated = !SEVERITY_URGENT.equals(severity);
        }

        if (isExpired(now)) {
            return new UpdateDecision(false, "expired", effSeverity, urgentEscalated, this, p);
        }

        if (TYPE_RELEASE.equals(type) && !p.latestVersion.isEmpty()) {
            int cmp = compareSemver(currentVersion, p.latestVersion);
            if (cmp > 0 || (cmp == 0 && (p.latestBuild <= 0 || currentBuild >= p.latestBuild))) {
                return new UpdateDecision(false, "up_to_date", effSeverity, urgentEscalated, this, p);
            }
        }

        if (alreadySeen && !urgentEscalated) {
            return new UpdateDecision(false, "already_seen", effSeverity, false, this, p);
        }
        if (alreadySeen && urgentEscalated) {
            // Even if dismissed earlier, an unsafe version stays suppressed only if desired;
            // v1 spec: never re-notify seen (notice_id, platform_build).
            return new UpdateDecision(false, "already_seen", effSeverity, true, this, p);
        }

        return new UpdateDecision(true, "show", effSeverity, urgentEscalated, this, p);
    }

    public static String seenKey(String noticeId, int platformBuild) {
        return nullToEmpty(noticeId) + "::" + platformBuild;
    }

    /**
     * Compares semantic versions (e.g., "2.2.17" vs "2.3.0"). Suffixes like "-preserve" are ignored.
     * Returns negative if a < b, 0 if equal, positive if a > b.
     */
    public static int compareSemver(String a, String b) {
        int[] pa = parseSemverParts(a);
        int[] pb = parseSemverParts(b);
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int[] parseSemverParts(String v) {
        if (v == null || v.isEmpty()) return new int[]{0};
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        String[] raw = s.split("\\.");
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            try {
                out[i] = Integer.parseInt(raw[i].trim());
            } catch (Exception e) {
                out[i] = 0;
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static UpdateManifest parseJson(String jsonText) {
        Object rootObj = new SimpleJson(jsonText).parse();
        if (!(rootObj instanceof Map)) {
            throw new IllegalArgumentException("Update manifest root must be a JSON object");
        }
        Map<String, Object> root = (Map<String, Object>) rootObj;
        Map<String, PlatformEntry> platforms = new LinkedHashMap<>();
        Object pObj = root.get("platforms");
        if (pObj instanceof Map) {
            Map<String, Object> pMap = (Map<String, Object>) pObj;
            for (Map.Entry<String, Object> e : pMap.entrySet()) {
                if (e.getValue() instanceof Map) {
                    Map<String, Object> pm = (Map<String, Object>) e.getValue();
                    platforms.put(e.getKey(), new PlatformEntry(
                            str(pm, "latest_version"),
                            intVal(pm, "latest_build"),
                            str(pm, "min_safe_version"),
                            str(pm, "download_url"),
                            str(pm, "sha256")));
                }
            }
        }
        return new UpdateManifest(
                str(root, "notice_id"),
                str(root, "type"),
                str(root, "expires_at"),
                str(root, "severity"),
                str(root, "title_ko"),
                str(root, "title_en"),
                str(root, "summary_ko"),
                str(root, "summary_en"),
                str(root, "notes_url"),
                platforms);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static int intVal(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
        }
        return 0;
    }

    /** Minimal zero-dependency RFC-8259 JSON parser (objects, arrays, strings, numbers, bool, null). */
    private static final class SimpleJson {
        private final String s;
        private int i;

        SimpleJson(String s) {
            this.s = s != null ? s : "";
        }

        Object parse() {
            skipWs();
            Object v = parseValue();
            skipWs();
            return v;
        }

        private Object parseValue() {
            skipWs();
            if (i >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = s.charAt(i);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't' && s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (c == 'f' && s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (c == 'n' && s.startsWith("null", i)) { i += 4; return null; }
            return parseNumber();
        }

        private Map<String, Object> parseObject() {
            i++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') { i++; return map; }
            while (i < s.length()) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expect('}');
                break;
            }
            return map;
        }

        private List<Object> parseArray() {
            i++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
            while (i < s.length()) {
                list.add(parseValue());
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expect(']');
                break;
            }
            return list;
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw new IllegalArgumentException("Bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            String hex = s.substring(i, i + 4);
                            sb.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                            break;
                        default: sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Number parseNumber() {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            boolean isFloat = false;
            if (i < s.length() && s.charAt(i) == '.') {
                isFloat = true;
                i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                isFloat = true;
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            String num = s.substring(start, i);
            return isFloat ? Double.parseDouble(num) : Long.parseLong(num);
        }

        private void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') i++;
                else break;
            }
        }

        private void expect(char ch) {
            if (i >= s.length() || s.charAt(i) != ch) {
                throw new IllegalArgumentException("Expected '" + ch + "' at " + i);
            }
            i++;
        }
    }
}
