package com.jaewon.malgeul;

import com.jaewon.updatechecker.UpdateManifest;
import org.junit.Test;
import java.time.Instant;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Malgeul v0.9.2 UpdateChecker v1규칙 검증 테스트.
 */
public class UpdateCheckerTest {

    private static final String SAMPLE_MANIFEST =
        "{\n" +
        "  \"schema_version\": 1,\n" +
        "  \"app_id\": \"malgeul\",\n" +
        "  \"notice_id\": \"2026-12-27-v0.9.2\",\n" +
        "  \"type\": \"release\",\n" +
        "  \"expires_at\": \"2027-02-01T00:00:00Z\",\n" +
        "  \"severity\": \"normal\",\n" +
        "  \"title_ko\": \"말글 v0.9.2 출시\",\n" +
        "  \"title_en\": \"Malgeul v0.9.2 Released\",\n" +
        "  \"summary_ko\": \"업데이트 알림 추가\",\n" +
        "  \"summary_en\": \"Added update checker\",\n" +
        "  \"notes_url\": \"https://github.com/organist1004/malgeul/releases/tag/v0.9.2\",\n" +
        "  \"platforms\": {\n" +
        "    \"android\": {\n" +
        "      \"latest_version\": \"0.9.2\",\n" +
        "      \"latest_build\": 82,\n" +
        "      \"min_safe_version\": \"0.9.1\",\n" +
        "      \"download_url\": \"https://example.com/malgeul_v0.9.2.apk\",\n" +
        "      \"sha256\": \"abc123\"\n" +
        "    }\n" +
        "  }\n" +
        "}";

    @Test
    public void testNormalUpdateShownWhenOlderSafeVersion() {
        UpdateManifest m = UpdateManifest.parseJson(SAMPLE_MANIFEST);
        UpdateManifest.UpdateDecision d = m.evaluate(
            "android", "0.9.1", 81, false, Instant.parse("2026-12-28T00:00:00Z"));
        assertTrue(d.shouldShow);
        assertEquals("show", d.reason);
        assertFalse(d.isUrgent());
        assertFalse(d.escalatedToUrgent);
        assertEquals("abc123", d.sha256);
    }

    @Test
    public void testMinSafeVersionEscalatesToUrgent() {
        UpdateManifest m = UpdateManifest.parseJson(SAMPLE_MANIFEST);
        UpdateManifest.UpdateDecision d = m.evaluate(
            "android", "0.9.0", 80, false, Instant.parse("2026-12-28T00:00:00Z"));
        assertTrue(d.shouldShow);
        assertTrue(d.isUrgent());
        assertTrue(d.escalatedToUrgent);
    }

    @Test
    public void testAlreadySeenSuppressed() {
        UpdateManifest m = UpdateManifest.parseJson(SAMPLE_MANIFEST);
        UpdateManifest.UpdateDecision d = m.evaluate(
            "android", "0.9.1", 81, true, Instant.parse("2026-12-28T00:00:00Z"));
        assertFalse(d.shouldShow);
        assertEquals("already_seen", d.reason);
        assertEquals("2026-12-27-v0.9.2::82", UpdateManifest.seenKey(m.noticeId, 82));
    }

    @Test
    public void testUpToDateImmediatelyHidesBanner() {
        UpdateManifest m = UpdateManifest.parseJson(SAMPLE_MANIFEST);
        UpdateManifest.UpdateDecision d = m.evaluate(
            "android", "0.9.2", 82, false, Instant.parse("2026-12-28T00:00:00Z"));
        assertFalse(d.shouldShow);
        assertEquals("up_to_date", d.reason);
    }

    @Test
    public void testExpiredAutoHidden() {
        UpdateManifest m = UpdateManifest.parseJson(SAMPLE_MANIFEST);
        UpdateManifest.UpdateDecision d = m.evaluate(
            "android", "0.9.1", 81, false, Instant.parse("2027-02-01T00:00:00Z"));
        assertFalse(d.shouldShow);
        assertEquals("expired", d.reason);
    }
}
