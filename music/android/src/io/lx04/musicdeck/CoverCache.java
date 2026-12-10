package io.lx04.musicdeck;

import android.content.ComponentCallbacks2;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 严格内存上限的专辑封面缓存与主色提取器。
 * 1. 所有墙面缩略图强制解码为 RGB_565 且 <= 128x128（单张 ~32KB）；
 * 2. LruCache 硬上限 2560 KB（2.5 MiB），杜绝 LX04 1GB 设备 OOM；
 * 3. 主黑胶封面单独 1 槽（<= 240x240 RGB_565），切歌覆盖；
 * 4. 固定 2 线程 + 并发排队上限保护，避免快速滑动导致网络与内存雪崩。
 */
public final class CoverCache {
    private static final int WALL_CACHE_MAX_KB = 2560;
    private static final int WALL_MAX_SIDE_PX = 128;
    private static final int HERO_MAX_SIDE_PX = 288;
    private static final int MAX_PENDING_TASKS = 24;

    public static final class CoverEntry {
        public final Bitmap bitmap;
        public final int primaryArgb;
        public final int secondaryArgb;
        public final long loadedAtMs;

        public CoverEntry(Bitmap bitmap, int primaryArgb, int secondaryArgb, long loadedAtMs) {
            this.bitmap = bitmap;
            this.primaryArgb = primaryArgb;
            this.secondaryArgb = secondaryArgb;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private final LruCache<String, CoverEntry> wallCache;
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private final AtomicInteger pendingCount = new AtomicInteger(0);
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile String heroKey = "";
    private volatile CoverEntry heroEntry = null;
    private volatile boolean released = false;

    public CoverCache() {
        this.wallCache = new LruCache<String, CoverEntry>(WALL_CACHE_MAX_KB) {
            @Override
            protected int sizeOf(String key, CoverEntry value) {
                if (value == null || value.bitmap == null || value.bitmap.isRecycled()) {
                    return 1;
                }
                return Math.max(1, value.bitmap.getByteCount() / 1024);
            }
        };
    }

    /** 读取墙面封面，未命中则按需异步下载解码；队列过满时跳过，等待下轮可见重绘 */
    public CoverEntry getOrRequestWall(final String key, final String url, final Runnable onReady) {
        if (released || key == null || key.isEmpty()) {
            return null;
        }
        CoverEntry cached = wallCache.get(key);
        if (cached != null && cached.bitmap != null && !cached.bitmap.isRecycled()) {
            return cached;
        }
        if (url == null || url.isEmpty()) {
            return null;
        }
        final String flightKey = "w:" + key;
        if (pendingCount.get() >= MAX_PENDING_TASKS || !inFlight.add(flightKey)) {
            return null;
        }
        pendingCount.incrementAndGet();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (released) {
                        return;
                    }
                    byte[] raw = downloadBytes(url, 8000);
                    Bitmap bmp = decodeBoundedRgb565(raw, WALL_MAX_SIDE_PX);
                    if (bmp != null) {
                        int[] palette = extractPalette(bmp);
                        wallCache.put(key, new CoverEntry(bmp, palette[0], palette[1], System.currentTimeMillis()));
                        if (onReady != null && !released) {
                            mainHandler.post(onReady);
                        }
                    }
                } finally {
                    inFlight.remove(flightKey);
                    pendingCount.decrementAndGet();
                }
            }
        });
        return null;
    }

    /** 查询或请求当前播放曲目的高清主黑胶封面（独立单槽，不挤占墙面 LRU） */
    public CoverEntry getOrRequestHero(final String key, final String albumMid, final String fallbackUrl, final Runnable onReady) {
        if (released || key == null || key.isEmpty()) {
            return null;
        }
        CoverEntry cur = heroEntry;
        if (key.equals(heroKey) && cur != null && cur.bitmap != null && !cur.bitmap.isRecycled()) {
            return cur;
        }
        final String targetUrl = (albumMid != null && !albumMid.isEmpty())
                ? MusicModels.buildCoverUrl(albumMid, 300)
                : MusicModels.normalizeCoverUrl(fallbackUrl, 300);
        if (targetUrl.isEmpty()) {
            return null;
        }
        final String flightKey = "h:" + key;
        if (!inFlight.add(flightKey)) {
            return null;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (released) {
                        return;
                    }
                    byte[] raw = downloadBytes(targetUrl, 10000);
                    Bitmap bmp = decodeBoundedRgb565(raw, HERO_MAX_SIDE_PX);
                    if (bmp != null) {
                        int[] palette = extractPalette(bmp);
                        heroKey = key;
                        heroEntry = new CoverEntry(bmp, palette[0], palette[1], System.currentTimeMillis());
                        if (onReady != null && !released) {
                            mainHandler.post(onReady);
                        }
                    }
                } finally {
                    inFlight.remove(flightKey);
                }
            }
        });
        return null;
    }

    /** 切换播放列表前调用：如超半数缩略图已无用可适当收缩，保持低内存占用 */
    public void trimForMemory(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            wallCache.trimToSize(WALL_CACHE_MAX_KB / 3);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            wallCache.trimToSize(WALL_CACHE_MAX_KB / 2);
        }
    }

    public void clearAll() {
        wallCache.evictAll();
        heroKey = "";
        heroEntry = null;
    }

    public void shutdown() {
        released = true;
        clearAll();
        executor.shutdownNow();
    }

    /** 直接把字节数组解码为限定边长的 RGB_565，避免大图瞬间爆堆 */
    public static Bitmap decodeBoundedRgb565(byte[] data, int maxSidePx) {
        if (data == null || data.length == 0) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / (sample * 2) >= maxSidePx) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            opts.inDither = true;
            Bitmap decoded = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (decoded == null) {
                return null;
            }
            int dw = decoded.getWidth();
            int dh = decoded.getHeight();
            if (dw > maxSidePx || dh > maxSidePx) {
                float ratio = Math.min((float) maxSidePx / dw, (float) maxSidePx / dh);
                int nw = Math.max(1, Math.round(dw * ratio));
                int nh = Math.max(1, Math.round(dh * ratio));
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true);
                if (scaled != decoded) {
                    decoded.recycle();
                }
                return scaled;
            }
            return decoded;
        } catch (OutOfMemoryError oom) {
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 8x8 稀疏采样提取柔和鲜明的主色与对比极光副色，零整图像素数组拷贝。
     */
    public static int[] extractPalette(Bitmap bmp) {
        int fallbackPrimary = 0xFF38BDF8;
        int fallbackSecondary = 0xFF6366F1;
        if (bmp == null || bmp.isRecycled()) {
            return new int[]{fallbackPrimary, fallbackSecondary};
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) {
            return new int[]{fallbackPrimary, fallbackSecondary};
        }
        float[] hsv = new float[3];
        int bestPrimary = fallbackPrimary;
        float bestPrimaryScore = -1f;
        int bestSecondary = fallbackSecondary;
        float bestSecondaryScore = -1f;

        int steps = 8;
        for (int yi = 1; yi < steps; yi++) {
            int y = (h * yi) / steps;
            for (int xi = 1; xi < steps; xi++) {
                int x = (w * xi) / steps;
                int px = bmp.getPixel(x, y);
                Color.colorToHSV(px, hsv);
                float sat = hsv[1];
                float val = hsv[2];
                if (val < 0.16f || val > 0.96f) {
                    continue;
                }
                float score = sat * 1.4f + (1f - Math.abs(val - 0.58f)) * 0.6f;
                if (score > bestPrimaryScore) {
                    bestPrimaryScore = score;
                    bestPrimary = px;
                }
            }
        }

        if (bestPrimaryScore < 0.25f) {
            return new int[]{fallbackPrimary, fallbackSecondary};
        }

        Color.colorToHSV(bestPrimary, hsv);
        float priHue = hsv[0];
        // 调高极光主色柔和饱和度与合适明度
        hsv[1] = Math.max(0.45f, Math.min(0.85f, hsv[1]));
        hsv[2] = Math.max(0.55f, Math.min(0.90f, hsv[2]));
        bestPrimary = Color.HSVToColor(hsv);

        for (int yi = 1; yi < steps; yi++) {
            int y = (h * yi) / steps;
            for (int xi = 1; xi < steps; xi++) {
                int x = (w * xi) / steps;
                int px = bmp.getPixel(x, y);
                Color.colorToHSV(px, hsv);
                if (hsv[2] < 0.18f) {
                    continue;
                }
                float dh = Math.abs(hsv[0] - priHue);
                if (dh > 180f) {
                    dh = 360f - dh;
                }
                float score = (dh / 180f) * 1.2f + hsv[1] * 0.8f;
                if (score > bestSecondaryScore && dh >= 28f) {
                    bestSecondaryScore = score;
                    bestSecondary = px;
                }
            }
        }

        if (bestSecondaryScore < 0f) {
            Color.colorToHSV(bestPrimary, hsv);
            hsv[0] = (hsv[0] + 46f) % 360f;
            hsv[1] = Math.max(0.42f, Math.min(0.80f, hsv[1]));
            hsv[2] = Math.max(0.52f, Math.min(0.88f, hsv[2]));
            bestSecondary = Color.HSVToColor(hsv);
        } else {
            Color.colorToHSV(bestSecondary, hsv);
            hsv[1] = Math.max(0.42f, Math.min(0.82f, hsv[1]));
            hsv[2] = Math.max(0.52f, Math.min(0.88f, hsv[2]));
            bestSecondary = Color.HSVToColor(hsv);
        }

        return new int[]{bestPrimary, bestSecondary};
    }

    private static byte[] downloadBytes(String rawUrl, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(rawUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", QQMusicClient.UA);
            conn.setRequestProperty("Referer", "https://y.qq.com/");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                InputStream is = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > 512 * 1024) {
                        return null;
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }
}
