package io.lx04.codexpet;

import java.util.TimeZone;

public final class QuotaModelTest {
    static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    public static void main(String[] args) {
        long now = 1795540000L;
        check(QuotaModel.effectivePercent(-1, now + 100, now, now) == -1, "Missing percent must remain -1");
        check(QuotaModel.effectivePercent(42, now + 100, now - 10, now) == 42, "Unexpired quota stays unchanged");
        check(QuotaModel.effectivePercent(42, now - 1, now - 100, now) == 100, "Expired reset window rolls to 100%");
        check(QuotaModel.effectivePercent(42, now - 100, now - 50, now) == 42, "Reset older than observation must not roll");

        check("5H RST --".equals(QuotaModel.formatReset("5H RST", -1, -1, 0, now)), "Missing reset shows --");
        check("5H RST READY".equals(QuotaModel.formatReset("5H RST", 100, 100, now + 1000, now)), "100% shows READY");
        check("5H RST 15m".equals(QuotaModel.formatReset("5H RST", 50, 50, now + 850, now)), "Sub-hour reset rounds up minutes");
        check("5H RST 2h05m".equals(QuotaModel.formatReset("5H RST", 50, 50, now + 7500, now)), "Sub-day reset shows hours and mins");
        check("7D RST 2d03h".equals(QuotaModel.formatReset("7D RST", 50, 50, now + 2 * 86400 + 3 * 3600 + 120, now)), "Multi-day reset shows days and hours");

        float ratio = QuotaModel.paceRatio(50, 50, now + 9000, now, 18000);
        check(Math.abs(ratio - 0.5f) < 0.01f, "Half window remaining yields 0.5 pace ratio");
        check(!QuotaModel.isPaceBehind(50, ratio), "50% remaining at 50% time remaining is on pace");
        check(QuotaModel.isPaceBehind(35, ratio), "35% remaining at 50% time remaining is behind pace");

        check(QuotaModel.isFresh(now - 300, now), "5m old observation is fresh");
        check(!QuotaModel.isFresh(now - 1200, now), "20m old observation is stale");
        TimeZone tz = TimeZone.getTimeZone("Asia/Shanghai");
        check(QuotaModel.formatSyncStamp("CODEX", 0, now, tz).equals("CODEX SYNC --"), "No observation formats SYNC --");
        check(QuotaModel.formatSyncStamp("CODEX", now - 60, now, tz).startsWith("CODEX SYNC "), "Fresh observation uses SYNC");
        check(QuotaModel.formatSyncStamp("AGY", now - 3600, now, tz).startsWith("AGY OLD "), "Stale observation uses OLD");
        check(QuotaModel.isLow(15) && !QuotaModel.isLow(16) && !QuotaModel.isLow(-1), "Low threshold is 0..15 inclusive");

        System.out.println("QuotaModel: all checks passed.");
    }
}
