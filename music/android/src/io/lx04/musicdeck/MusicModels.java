package io.lx04.musicdeck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 8 音乐数据模型、QQ 音乐哈希算法、歌词清洗与横向扫光进度计算工具。
 * 不依赖 android.* 包，可直接由桌面 JVM 单元测试编译运行。
 */
public final class MusicModels {
    private static final int[] OFFICIAL_COVER_SIZES = new int[]{68, 90, 126, 150, 180, 300, 500, 800};
    private static final Pattern LRC_TAG_PATTERN = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern HEX_ENTITY_PATTERN = Pattern.compile("&#x([0-9a-fA-F]+);");
    private static final Pattern DEC_ENTITY_PATTERN = Pattern.compile("&#(\\d+);");
    private static final Pattern PHOTO_SIZE_PATTERN = Pattern.compile("(T00[12]R)\\d+x\\d+(M000)");
    private static final Pattern ZEROS_ALBUM_PATTERN = Pattern.compile("T002R\\d+x\\d+M0000{10,}");

    private MusicModels() {
    }

    /** 歌曲实体 */
    public static final class SongItem {
        public final String id;
        public final String mid;
        public final String mediaMid;
        public final String name;
        public final String artist;
        public final String album;
        public final String albumMid;
        public final int durationSec;
        public final boolean vipOnly;
        public final String coverUrl;

        public SongItem(
                String id,
                String mid,
                String mediaMid,
                String name,
                String artist,
                String album,
                String albumMid,
                int durationSec,
                boolean vipOnly,
                String coverUrl) {
            this.id = safeStr(id);
            this.mid = safeStr(mid);
            this.mediaMid = safeStr(mediaMid);
            this.name = safeStr(name);
            this.artist = safeStr(artist);
            this.album = safeStr(album);
            this.albumMid = safeStr(albumMid);
            this.durationSec = Math.max(0, durationSec);
            this.vipOnly = vipOnly;
            String normalized = normalizeCoverUrl(coverUrl, 150);
            if (normalized.isEmpty()) {
                normalized = buildCoverUrl(this.albumMid, 150);
            }
            this.coverUrl = normalized;
        }

        public String cacheKey() {
            if (!albumMid.isEmpty()) {
                return "alb:" + albumMid;
            }
            if (!mid.isEmpty()) {
                return "song:" + mid;
            }
            return "id:" + id;
        }
    }

    /** 歌单实体 */
    public static final class PlaylistItem {
        public final String id;
        public final String dirId;
        public final String name;
        public final String coverUrl;
        public final int trackCount;
        public final boolean subscribed;
        public final String sourceTag;

        public PlaylistItem(
                String id,
                String dirId,
                String name,
                String coverUrl,
                int trackCount,
                boolean subscribed,
                String sourceTag) {
            this.id = safeStr(id);
            this.dirId = safeStr(dirId);
            this.name = safeStr(name);
            this.coverUrl = normalizeCoverUrl(coverUrl, 150);
            this.trackCount = Math.max(0, trackCount);
            this.subscribed = subscribed;
            this.sourceTag = safeStr(sourceTag);
        }
    }

    /** 单行歌词 */
    public static final class LyricLine {
        public final long timeMs;
        public final String text;
        public final String trans;

        public LyricLine(long timeMs, String text, String trans) {
            this.timeMs = Math.max(0L, timeMs);
            this.text = safeStr(text);
            this.trans = safeStr(trans);
        }
    }

    /** 登录账号资料 */
    public static final class UserProfile {
        public final boolean loggedIn;
        public final String uin;
        public final String nickname;
        public final String vipLabel;
        public final String loginChannel;

        public UserProfile(boolean loggedIn, String uin, String nickname, String vipLabel, String loginChannel) {
            this.loggedIn = loggedIn;
            this.uin = safeStr(uin);
            this.nickname = safeStr(nickname);
            this.vipLabel = safeStr(vipLabel);
            this.loginChannel = safeStr(loginChannel);
        }

        public String maskedUin() {
            if (uin.length() <= 4) {
                return uin;
            }
            return uin.substring(0, 2) + "***" + uin.substring(uin.length() - 3);
        }
    }

    /** 扫码会话 */
    public static final class QrSession {
        public final String channel;
        public final String qrsig;
        public final String ptqrtoken;
        public final String uuid;
        public final byte[] imageBytes;

        public QrSession(String channel, String qrsig, String ptqrtoken, String uuid, byte[] imageBytes) {
            this.channel = safeStr(channel);
            this.qrsig = safeStr(qrsig);
            this.ptqrtoken = safeStr(ptqrtoken);
            this.uuid = safeStr(uuid);
            this.imageBytes = imageBytes;
        }
    }

    /** 扫码轮询结果 */
    public static final class QrPollResult {
        public enum Status {
            WAIT,
            SCANNED,
            EXPIRED,
            CANCELLED,
            SUCCESS,
            ERROR
        }

        public final Status status;
        public final String message;
        public final String cookieHeader;
        public final String uin;
        public final String nickname;
        public final String channel;

        public QrPollResult(Status status, String message, String cookieHeader, String uin, String nickname, String channel) {
            this.status = status;
            this.message = safeStr(message);
            this.cookieHeader = safeStr(cookieHeader);
            this.uin = safeStr(uin);
            this.nickname = safeStr(nickname);
            this.channel = safeStr(channel);
        }
    }

    /** 播放地址解析结果 */
    public static final class PlayUrlResult {
        public final boolean playable;
        public final String url;
        public final String qualityLabel;
        public final String restrictionMessage;
        public final boolean needLogin;

        public PlayUrlResult(boolean playable, String url, String qualityLabel, String restrictionMessage, boolean needLogin) {
            this.playable = playable;
            this.url = safeStr(url);
            this.qualityLabel = safeStr(qualityLabel);
            this.restrictionMessage = safeStr(restrictionMessage);
            this.needLogin = needLogin;
        }
    }

    /** 对齐 qq-login-qr.js hash33(qrsig) 算法 */
    public static int hash33(String qrsig) {
        int e = 0;
        if (qrsig != null) {
            for (int i = 0; i < qrsig.length(); i++) {
                e += (e << 5) + qrsig.charAt(i);
            }
        }
        return e & 0x7fffffff;
    }

    /** 对齐 qq-login-qr.js getGtk(pSkey) 算法 */
    public static int getGtk(String pSkey) {
        int hash = 5381;
        if (pSkey != null) {
            for (int i = 0; i < pSkey.length(); i++) {
                hash += (hash << 5) + pSkey.charAt(i);
            }
        }
        return hash & 0x7fffffff;
    }

    /** 还原 HTML 数字实体与常见命名实体 */
    public static String decodeHtmlEntities(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = text;
        Matcher hexM = HEX_ENTITY_PATTERN.matcher(s);
        StringBuffer hexSb = new StringBuffer();
        while (hexM.find()) {
            try {
                int cp = Integer.parseInt(hexM.group(1), 16);
                hexM.appendReplacement(hexSb, Matcher.quoteReplacement(String.valueOf((char) cp)));
            } catch (Exception ignored) {
            }
        }
        hexM.appendTail(hexSb);
        s = hexSb.toString();

        Matcher decM = DEC_ENTITY_PATTERN.matcher(s);
        StringBuffer decSb = new StringBuffer();
        while (decM.find()) {
            try {
                int cp = Integer.parseInt(decM.group(1), 10);
                decM.appendReplacement(decSb, Matcher.quoteReplacement(String.valueOf((char) cp)));
            } catch (Exception ignored) {
            }
        }
        decM.appendTail(decSb);
        s = decSb.toString();

        return s.replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&");
    }

    /** 对齐 QQ 官方允许的封面尺寸集合 {68, 90, 126, 150, 180, 300, 500, 800} */
    public static int snapOfficialCoverSize(int preferredPx) {
        int want = Math.max(1, preferredPx);
        int best = OFFICIAL_COVER_SIZES[0];
        int bestDiff = Math.abs(want - best);
        for (int i = 1; i < OFFICIAL_COVER_SIZES.length; i++) {
            int px = OFFICIAL_COVER_SIZES[i];
            int diff = Math.abs(want - px);
            if (diff < bestDiff || (diff == bestDiff && px > best)) {
                best = px;
                bestDiff = diff;
            }
        }
        return best;
    }

    /** 构造轻量防 OOM 专辑封面 URL */
    public static String buildCoverUrl(String albumMid, int preferredPx) {
        String mid = safeStr(albumMid);
        if (mid.isEmpty() || mid.matches("0{10,}")) {
            return "";
        }
        int px = snapOfficialCoverSize(preferredPx <= 0 ? 150 : preferredPx);
        return "https://y.gtimg.cn/music/photo_new/T002R" + px + "x" + px + "M000" + mid + ".jpg?max_age=2592000";
    }

    /** 清洗并规范化 QQ 封面链接（补 https、换 y.gtimg.cn、对齐官方尺寸） */
    public static String normalizeCoverUrl(String rawUrl, int preferredPx) {
        String url = safeStr(rawUrl);
        if (url.isEmpty()) {
            return "";
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        } else if (url.toLowerCase(Locale.US).startsWith("http://")) {
            String lower = url.toLowerCase(Locale.US);
            if (lower.contains("qq.com") || lower.contains("gtimg.cn") || lower.contains("qlogo.cn") || lower.contains("qpic.cn")) {
                url = "https://" + url.substring(7);
            }
        }
        url = url.replace("://y.qq.com/music/photo_new/", "://y.gtimg.cn/music/photo_new/");
        if (url.contains("mediastyle/") && url.contains("cover_qzone")) {
            return "";
        }
        if (ZEROS_ALBUM_PATTERN.matcher(url).find()) {
            return "";
        }
        if (preferredPx > 0 && PHOTO_SIZE_PATTERN.matcher(url).find()) {
            int px = snapOfficialCoverSize(preferredPx);
            url = PHOTO_SIZE_PATTERN.matcher(url).replaceAll("$1" + px + "x" + px + "$2");
        }
        return url;
    }

    /** 解析 LRC 文本并清洗冗余版权声明（参考 Folia filtering.ts），按时间升序排列 */
    public static List<LyricLine> parseLrc(String rawLrc) {
        List<LyricLine> result = new ArrayList<LyricLine>();
        if (rawLrc == null || rawLrc.trim().isEmpty()) {
            return result;
        }
        String normalized = decodeHtmlEntities(rawLrc).replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Matcher m = LRC_TAG_PATTERN.matcher(trimmed);
            List<Long> timestamps = new ArrayList<Long>();
            int lastEnd = 0;
            while (m.find()) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String frac = m.group(3);
                long ms = 0L;
                if (frac != null && !frac.isEmpty()) {
                    if (frac.length() == 1) {
                        ms = Long.parseLong(frac) * 100L;
                    } else if (frac.length() == 2) {
                        ms = Long.parseLong(frac) * 10L;
                    } else {
                        ms = Long.parseLong(frac.substring(0, 3));
                    }
                }
                timestamps.add(min * 60000L + sec * 1000L + ms);
                lastEnd = m.end();
            }
            if (timestamps.isEmpty()) {
                continue;
            }
            String content = trimmed.substring(lastEnd).trim();
            if (isNoiseLyricLine(content)) {
                continue;
            }
            for (Long ts : timestamps) {
                result.add(new LyricLine(ts.longValue(), content, ""));
            }
        }
        Collections.sort(result, new Comparator<LyricLine>() {
            @Override
            public int compare(LyricLine a, LyricLine b) {
                return Long.compare(a.timeMs, b.timeMs);
            }
        });
        return result;
    }

    private static boolean isNoiseLyricLine(String content) {
        if (content.isEmpty() || content.startsWith("//")) {
            return true;
        }
        return content.contains("享有本翻译作品的著作权")
                || content.contains("未经许可，不得使用")
                || content.contains("TME享有")
                || content.equals("-");
    }

    /** 查找当前播放时刻命中的最后一条歌词索引（无命中返回 -1） */
    public static int findActiveLyricIndex(List<LyricLine> lines, long positionMs) {
        if (lines == null || lines.isEmpty()) {
            return -1;
        }
        int active = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= positionMs) {
                active = i;
            } else {
                break;
            }
        }
        return active;
    }

    /**
     * 计算当前高亮歌词行的横向扫光进度（0.0 ~ 1.0），用于复刻 Folia Monet Sweep 柔和流光跟唱。
     */
    public static float computeLineSweepProgress(List<LyricLine> lines, int activeIdx, long positionMs, long totalDurationMs) {
        if (lines == null || activeIdx < 0 || activeIdx >= lines.size()) {
            return 0f;
        }
        long startMs = lines.get(activeIdx).timeMs;
        long endMs;
        if (activeIdx + 1 < lines.size()) {
            endMs = lines.get(activeIdx + 1).timeMs;
        } else if (totalDurationMs > startMs + 500L) {
            endMs = Math.min(totalDurationMs, startMs + 6000L);
        } else {
            endMs = startMs + 4200L;
        }
        // 给行尾留一点余韵，避免最后一个字还没亮完就切行
        long span = Math.max(450L, (long) ((endMs - startMs) * 0.88f));
        float raw = (positionMs - startMs) / (float) span;
        if (raw <= 0f) {
            return 0f;
        }
        if (raw >= 1f) {
            return 1f;
        }
        return raw;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }
}
