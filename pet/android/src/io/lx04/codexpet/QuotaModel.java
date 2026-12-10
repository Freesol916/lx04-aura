package io.lx04.codexpet;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Pure Java client-side quota calculation, reset countdown, pace marker, and freshness formatter. */
public final class QuotaModel {
    static final long FRESH_SECONDS = 15L * 60L;
    static final long WINDOW_5H_SECONDS = 5L * 3600L;
    static final long WINDOW_7D_SECONDS = 7L * 86400L;
    static final int LOW_THRESHOLD = 15;

    private QuotaModel() {}

    static int effectivePercent(int rawPct, long resetAtSec, long observedAtSec, long nowSec) {
        if (rawPct < 0 || rawPct > 100) return -1;
        if (nowSec > 0L && resetAtSec > 0L
                && (observedAtSec <= 0L || resetAtSec > observedAtSec)
                && nowSec >= resetAtSec) {
            return 100;
        }
        return rawPct;
    }

    static boolean isLow(int pct) {
        return pct >= 0 && pct <= LOW_THRESHOLD;
    }

    static boolean hasValidObservation(long observedAtSec, long nowSec) {
        return observedAtSec > 0L && nowSec > 0L && observedAtSec <= nowSec + 120L;
    }

    static boolean isFresh(long observedAtSec, long nowSec) {
        return hasValidObservation(observedAtSec, nowSec) && (nowSec - observedAtSec) <= FRESH_SECONDS;
    }

    static String formatReset(String prefix, int rawPct, int effectivePct, long resetAtSec, long nowSec) {
        if (rawPct < 0 || effectivePct < 0) return prefix + " --";
        if (effectivePct >= 100 || resetAtSec <= 0L || nowSec <= 0L || resetAtSec <= nowSec) {
            return prefix + " READY";
        }
        long rem = Math.max(0L, resetAtSec - nowSec);
        if (rem < 3600L) {
            long mins = Math.max(1L, (rem + 59L) / 60L);
            return String.format(Locale.US, "%s %dm", prefix, mins);
        }
        if (rem < 86400L) {
            long hours = rem / 3600L;
            long mins = (rem % 3600L) / 60L;
            return String.format(Locale.US, "%s %dh%02dm", prefix, hours, mins);
        }
        long days = rem / 86400L;
        long hours = (rem % 86400L) / 3600L;
        return String.format(Locale.US, "%s %dd%02dh", prefix, days, hours);
    }

    static float paceRatio(int rawPct, int effectivePct, long resetAtSec, long nowSec, long windowSec) {
        if (rawPct < 0 || effectivePct < 0 || effectivePct >= 100 || resetAtSec <= 0L
                || nowSec <= 0L || resetAtSec <= nowSec || windowSec <= 0L) {
            return -1f;
        }
        long rem = resetAtSec - nowSec;
        if (rem >= windowSec) return -1f;
        float ratio = (float) rem / (float) windowSec;
        return Math.max(0f, Math.min(1f, ratio));
    }

    static boolean isPaceBehind(int effectivePct, float ratio) {
        if (effectivePct < 0 || ratio < 0f) return false;
        return (float) effectivePct < (ratio * 100f - 10f);
    }

    static String formatSyncStamp(String label, long observedAtSec, long nowSec, TimeZone tz) {
        if (!hasValidObservation(observedAtSec, nowSec)) return label + " SYNC --";
        TimeZone zone = tz != null ? tz : TimeZone.getTimeZone("Asia/Shanghai");
        Date obsDate = new Date(observedAtSec * 1000L);
        if (isFresh(observedAtSec, nowSec)) {
            SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
            hm.setTimeZone(zone);
            return label + " SYNC " + hm.format(obsDate);
        }
        SimpleDateFormat ymd = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        ymd.setTimeZone(zone);
        boolean sameDay = ymd.format(obsDate).equals(ymd.format(new Date(nowSec * 1000L)));
        SimpleDateFormat fmt = new SimpleDateFormat(sameDay ? "HH:mm" : "MM-dd", Locale.US);
        fmt.setTimeZone(zone);
        return label + " OLD " + fmt.format(obsDate);
    }
}
