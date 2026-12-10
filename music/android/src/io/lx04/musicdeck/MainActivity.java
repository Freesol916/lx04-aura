package io.lx04.musicdeck;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/**
 * LX04 唱片音乐 v2.1 —— 深度融合 Folia 美学与动效基因：
 * 1. 48 组 6x6 机械齿轮展开让位（BLOCK_REFLOWS + 460ms [0.22,1,0.36,1] 缓出）；
 * 2. 展开海报内直嵌无框播控（Borderless Chrome）与海报内悬浮流光歌词（In-Poster Lattice Lyrics）；
 * 3. 画廊级色调统一暗纱（Poster Tint）、开场对角波浪（Opening Wave）与熄灯聚光（Lights-Out）；
 * 4. 沉浸舞台：莫奈双八度周期呼吸极光（Monet Drift）+ 探出式黑胶艺术封套（Sleeve & Peek Vinyl）+ 5 行弹簧阻尼流光扫过歌词（Tap-to-Seek）；
 * 5. 纯原生 Android Canvas + 2.5 MiB RGB_565 限额缓存，零每帧对象分配，严守 LX04 1GB 内存红线。
 */
public final class MainActivity extends Activity implements MusicState.Listener, LocalAudioController.Listener {
    private static final float BASE_W = 800f;
    private static final float BASE_H = 480f;

    private static final int MODE_LOCAL = 0;
    private static final int MODE_PC = 1;

    private static final int TAB_WALL = 0;
    private static final int TAB_STAGE = 1;
    private static final int TAB_PLAYLISTS = 2;

    private static final int OVERLAY_NONE = 0;
    private static final int OVERLAY_QR = 1;
    private static final int OVERLAY_ACCOUNT = 2;
    private static final int OVERLAY_SETTINGS = 3;

    private static final int PL_SOURCE_RECOMMEND = 0;
    private static final int PL_SOURCE_USER = 1;

    private static final int MAX_WALL_SONGS = 5000;
    private static final float WALL_CELL_PX = 48f;
    private static final float WALL_GAP_PX = 6f;
    private static final float WALL_ORIGIN_X = 16f;
    private static final float WALL_ORIGIN_Y = 48f;
    private static final float SCALE_MIN = 0.52f;
    private static final float SCALE_MAX = 1.65f;
    private static final long REFLOW_DURATION_MS = 460L;
    private static final long CAM_PAN_DURATION_MS = 420L;

    private static final int[] PLACEHOLDER_PALETTE = new int[]{
            0xFF1A2B3C, 0xFF26203B, 0xFF33202A, 0xFF18312D,
            0xFF2F281E, 0xFF1E283D, 0xFF2C1E33, 0xFF1B2C36
    };

    private MusicDeckView deckView;
    private QQMusicClient qqClient;
    private CoverCache coverCache;
    private LocalAudioController localAudio;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService actionWriter = Executors.newSingleThreadExecutor();
    private final AtomicInteger qrSessionToken = new AtomicInteger(0);

    private File actionFile;
    private File actionTmpFile;

    private volatile int playMode = MODE_PC;
    private volatile int activeTab = TAB_WALL;
    private volatile boolean lightsOutMode = false;
    private volatile int overlayMode = OVERLAY_NONE;
    private volatile int playlistSourceTab = PL_SOURCE_RECOMMEND;
    private volatile float currentBrightness = -1f;

    private volatile MusicModels.UserProfile userProfile;
    private volatile List<MusicModels.PlaylistItem> recommendPlaylists = Collections.emptyList();
    private volatile List<MusicModels.PlaylistItem> userPlaylists = Collections.emptyList();
    private volatile MusicModels.PlaylistItem currentPlaylist = null;
    private volatile List<MusicModels.SongItem> wallSongs = Collections.emptyList();
    private volatile int expandedSongIndex = -1;
    private volatile RecordWallLayout.InfiniteGeometry infiniteGeometry =
            RecordWallLayout.createInfiniteGeometry(0, WALL_CELL_PX, WALL_GAP_PX);
    private volatile boolean libraryLoading = false;
    private volatile String libraryTip = "正在同步唱片画廊...";

    // 扫码弹窗状态
    private volatile String qrChannel = "qq";
    private volatile MusicModels.QrSession currentQrSession = null;
    private volatile Bitmap qrBitmap = null;
    private volatile String qrStatusText = "正在获取二维码...";
    private volatile boolean qrExpired = false;
    private volatile boolean qrScanned = false;

    private final Runnable frameTicker = new Runnable() {
        @Override
        public void run() {
            if (deckView != null) {
                boolean activeAnim = deckView.stepFrame();
                deckView.invalidate();
                handler.postDelayed(this, activeAnim ? 36L : 800L);
            }
        }
    };

    private final Runnable qrPollLoop = new Runnable() {
        @Override
        public void run() {
            if (overlayMode != OVERLAY_QR) {
                return;
            }
            final int token = qrSessionToken.get();
            final MusicModels.QrSession session = currentQrSession;
            if (session == null || qrExpired) {
                return;
            }
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    final MusicModels.QrPollResult res = "wechat".equals(session.channel)
                            ? qqClient.pollWechatQr(session)
                            : qqClient.pollQqQr(session);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (overlayMode != OVERLAY_QR || token != qrSessionToken.get()) {
                                return;
                            }
                            if (res.status == MusicModels.QrPollResult.Status.SUCCESS) {
                                closeOverlay();
                                userProfile = qqClient.getSavedProfile();
                                playlistSourceTab = PL_SOURCE_USER;
                                loadUserLibraryAndDefaultWall();
                                localAudio.showToast("已登录：" + userProfile.nickname, 3000L);
                                return;
                            }
                            qrStatusText = res.message;
                            if (res.status == MusicModels.QrPollResult.Status.EXPIRED
                                    || res.status == MusicModels.QrPollResult.Status.CANCELLED) {
                                qrExpired = true;
                                qrScanned = false;
                                if (deckView != null) {
                                    deckView.invalidate();
                                }
                                return;
                            }
                            qrScanned = (res.status == MusicModels.QrPollResult.Status.SCANNED);
                            if (res.status == MusicModels.QrPollResult.Status.ERROR) {
                                qrExpired = true;
                            }
                            if (deckView != null) {
                                deckView.invalidate();
                            }
                            if (!qrExpired) {
                                handler.postDelayed(qrPollLoop, "wechat".equals(session.channel) ? 1200L : 2000L);
                            }
                        }
                    });
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();

        File filesDir = getExternalFilesDir(null);
        if (filesDir != null) {
            filesDir.mkdirs();
            actionFile = new File(filesDir, "action.json");
            actionTmpFile = new File(filesDir, "action.json.tmp");
            seedExistingActionSeq();
        }

        qqClient = new QQMusicClient(this);
        coverCache = new CoverCache();
        localAudio = new LocalAudioController(this, qqClient);
        userProfile = qqClient.getSavedProfile();

        deckView = new MusicDeckView(this);
        setContentView(deckView);

        bootstrapMusicLibrary();
    }

    private void seedExistingActionSeq() {
        if (actionFile == null || !actionFile.exists()) {
            return;
        }
        try {
            byte[] data = new byte[(int) Math.min(512, actionFile.length())];
            java.io.FileInputStream fis = new java.io.FileInputStream(actionFile);
            int read = fis.read(data);
            fis.close();
            if (read > 0) {
                JSONObject obj = new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
                MusicState.getInstance().seedActionSeq(obj.optLong("seq", 0L));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        MusicState.getInstance().addListener(this);
        localAudio.addListener(this);
        handler.removeCallbacks(frameTicker);
        handler.post(frameTicker);
    }

    @Override
    protected void onPause() {
        MusicState.getInstance().removeListener(this);
        localAudio.removeListener(this);
        handler.removeCallbacks(frameTicker);
        handler.removeCallbacks(qrPollLoop);
        super.onPause();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (coverCache != null) {
            coverCache.trimForMemory(level);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (coverCache != null) {
            coverCache.clearAll();
        }
    }

    @Override
    protected void onDestroy() {
        qrSessionToken.incrementAndGet();
        handler.removeCallbacksAndMessages(null);
        clearQrBitmap();
        if (localAudio != null) {
            localAudio.release();
        }
        if (coverCache != null) {
            coverCache.shutdown();
        }
        bgExecutor.shutdownNow();
        actionWriter.shutdown();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    public void onMusicUpdated() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (deckView != null) {
                    deckView.syncPcCoverFromState();
                    deckView.invalidate();
                    scheduleImmediateTick();
                }
            }
        });
    }

    @Override
    public void onPlaybackChanged() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (deckView != null) {
                    deckView.onLocalPlaybackChanged();
                    deckView.invalidate();
                    scheduleImmediateTick();
                }
            }
        });
    }

    private void scheduleImmediateTick() {
        handler.removeCallbacks(frameTicker);
        handler.post(frameTicker);
    }

    // ==================== 曲库与歌单异步同步 ====================

    private void bootstrapMusicLibrary() {
        libraryLoading = true;
        libraryTip = userProfile != null && userProfile.loggedIn ? "正在同步我的画廊..." : "正在加载精选画廊...";
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                if (userProfile != null && userProfile.loggedIn) {
                    MusicModels.UserProfile refreshed = qqClient.fetchAndRefreshUserProfile();
                    userProfile = refreshed;
                    if (refreshed.loggedIn) {
                        List<MusicModels.PlaylistItem> myLists = qqClient.fetchUserPlaylists();
                        userPlaylists = myLists;
                        List<MusicModels.PlaylistItem> recLists = qqClient.fetchRecommendPlaylists(12);
                        recommendPlaylists = recLists;
                        MusicModels.PlaylistItem initialPl = null;
                        List<MusicModels.SongItem> initialSongs = Collections.emptyList();
                        for (int i = 0; i < myLists.size() && i < 3; i++) {
                            MusicModels.PlaylistItem pl = myLists.get(i);
                            List<MusicModels.SongItem> s = qqClient.fetchPlaylistSongs(pl, false);
                            if (!s.isEmpty()) {
                                initialPl = pl;
                                initialSongs = s;
                                break;
                            }
                        }
                        if (initialSongs.isEmpty() && !recLists.isEmpty()) {
                            initialPl = recLists.get(0);
                            initialSongs = qqClient.fetchPlaylistSongs(initialPl, true);
                        }
                        final MusicModels.PlaylistItem fPl = initialPl;
                        final List<MusicModels.SongItem> fSongs = initialSongs;
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                playlistSourceTab = PL_SOURCE_USER;
                                applyLoadedPlaylist(fPl, fSongs);
                            }
                        });
                        return;
                    }
                }

                final List<MusicModels.PlaylistItem> recLists = qqClient.fetchRecommendPlaylists(14);
                recommendPlaylists = recLists;
                MusicModels.PlaylistItem firstPl = null;
                List<MusicModels.SongItem> firstSongs = Collections.emptyList();
                for (int i = 0; i < recLists.size() && i < 3; i++) {
                    MusicModels.PlaylistItem candidate = recLists.get(i);
                    List<MusicModels.SongItem> s = qqClient.fetchPlaylistSongs(candidate, true);
                    if (!s.isEmpty()) {
                        firstPl = candidate;
                        firstSongs = s;
                        break;
                    }
                }
                final MusicModels.PlaylistItem fPl = firstPl;
                final List<MusicModels.SongItem> fSongs = firstSongs;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        playlistSourceTab = PL_SOURCE_RECOMMEND;
                        applyLoadedPlaylist(fPl, fSongs);
                    }
                });
            }
        });
    }

    private void loadUserLibraryAndDefaultWall() {
        libraryLoading = true;
        libraryTip = "正在同步歌单与我喜欢...";
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<MusicModels.PlaylistItem> myLists = qqClient.fetchUserPlaylists();
                userPlaylists = myLists;
                MusicModels.PlaylistItem chosen = null;
                List<MusicModels.SongItem> songs = Collections.emptyList();
                for (int i = 0; i < myLists.size() && i < 4; i++) {
                    MusicModels.PlaylistItem pl = myLists.get(i);
                    List<MusicModels.SongItem> loaded = qqClient.fetchPlaylistSongs(pl, false);
                    if (!loaded.isEmpty()) {
                        chosen = pl;
                        songs = loaded;
                        break;
                    }
                }
                final MusicModels.PlaylistItem fChosen = chosen;
                final List<MusicModels.SongItem> fSongs = songs;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fSongs.isEmpty()) {
                            libraryLoading = false;
                            libraryTip = "请从曲库中挑选歌单";
                            activeTab = TAB_PLAYLISTS;
                            if (deckView != null) {
                                deckView.invalidate();
                            }
                        } else {
                            applyLoadedPlaylist(fChosen, fSongs);
                            activeTab = TAB_WALL;
                        }
                    }
                });
            }
        });
    }

    private void openPlaylistOnWall(final MusicModels.PlaylistItem playlist) {
        if (playlist == null) {
            return;
        }
        libraryLoading = true;
        libraryTip = "正在展开「" + playlist.name + "」...";
        if (deckView != null) {
            deckView.invalidate();
        }
        final boolean sortFree = userProfile == null || !userProfile.loggedIn;
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<MusicModels.SongItem> songs = qqClient.fetchPlaylistSongs(playlist, sortFree);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (songs.isEmpty()) {
                            libraryLoading = false;
                            libraryTip = "该歌单暂无可读取曲目";
                            localAudio.showToast("该歌单暂无可读取曲目", 2600L);
                        } else {
                            applyLoadedPlaylist(playlist, songs);
                            activeTab = TAB_WALL;
                        }
                        if (deckView != null) {
                            deckView.invalidate();
                        }
                    }
                });
            }
        });
    }

    private void applyLoadedPlaylist(MusicModels.PlaylistItem pl, List<MusicModels.SongItem> songs) {
        libraryLoading = false;
        currentPlaylist = pl;
        List<MusicModels.SongItem> safeList = songs == null
                ? Collections.<MusicModels.SongItem>emptyList()
                : (songs.size() > MAX_WALL_SONGS ? songs.subList(0, MAX_WALL_SONGS) : songs);
        wallSongs = safeList;
        expandedSongIndex = -1;
        infiniteGeometry = RecordWallLayout.createInfiniteGeometry(wallSongs.size(), WALL_CELL_PX, WALL_GAP_PX);
        if (wallSongs.isEmpty()) {
            libraryTip = "暂未获取到曲目，轻触右上时钟可刷新";
        } else {
            libraryTip = "";
            boolean isCurrentlyPlaying = localAudio.getState() == LocalAudioController.PlayState.PLAYING
                    || localAudio.getState() == LocalAudioController.PlayState.LOADING;
            localAudio.setQueue(wallSongs, !isCurrentlyPlaying);
        }
        if (deckView != null) {
            deckView.onNewPlaylistApplied();
            deckView.invalidate();
        }
        scheduleImmediateTick();
    }

    // ==================== 扫码与系统面板流程 ====================

    private void openQrLoginOverlay(String channel) {
        qrChannel = "wechat".equals(channel) ? "wechat" : "qq";
        overlayMode = OVERLAY_QR;
        refreshQrCode();
    }

    private void refreshQrCode() {
        final int token = qrSessionToken.incrementAndGet();
        final String ch = qrChannel;
        handler.removeCallbacks(qrPollLoop);
        clearQrBitmap();
        currentQrSession = null;
        qrExpired = false;
        qrScanned = false;
        qrStatusText = "wechat".equals(ch) ? "正在获取微信二维码..." : "正在获取手机 QQ 二维码...";
        if (deckView != null) {
            deckView.invalidate();
        }

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final MusicModels.QrSession session = "wechat".equals(ch)
                            ? qqClient.createWechatQr()
                            : qqClient.createQqQr();
                    final Bitmap decoded = session.imageBytes != null
                            ? BitmapFactory.decodeByteArray(session.imageBytes, 0, session.imageBytes.length)
                            : null;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (overlayMode != OVERLAY_QR || token != qrSessionToken.get()) {
                                if (decoded != null) {
                                    decoded.recycle();
                                }
                                return;
                            }
                            if (decoded == null) {
                                qrExpired = true;
                                qrStatusText = "二维码解析失败，请点击刷新";
                            } else {
                                clearQrBitmap();
                                qrBitmap = decoded;
                                currentQrSession = session;
                                qrExpired = false;
                                qrScanned = false;
                                qrStatusText = "wechat".equals(ch) ? "请使用手机微信扫描二维码" : "请使用手机 QQ 扫描二维码";
                                handler.postDelayed(qrPollLoop, 1800L);
                            }
                            if (deckView != null) {
                                deckView.invalidate();
                            }
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (overlayMode != OVERLAY_QR || token != qrSessionToken.get()) {
                                return;
                            }
                            qrExpired = true;
                            qrStatusText = "获取二维码失败，请检查音箱网络";
                            if (deckView != null) {
                                deckView.invalidate();
                            }
                        }
                    });
                }
            }
        });
    }

    private void closeOverlay() {
        qrSessionToken.incrementAndGet();
        handler.removeCallbacks(qrPollLoop);
        overlayMode = OVERLAY_NONE;
        currentQrSession = null;
        clearQrBitmap();
        if (deckView != null) {
            deckView.invalidate();
        }
    }

    private void clearQrBitmap() {
        Bitmap old = qrBitmap;
        qrBitmap = null;
        if (old != null && !old.isRecycled()) {
            old.recycle();
        }
    }

    private void dispatchDeviceAction(final String action) {
        if (actionFile == null || !MusicState.ALLOWED_ACTIONS.contains(action)) {
            return;
        }
        final long seq = MusicState.getInstance().nextActionSeq();
        final long ts = System.currentTimeMillis();
        final String json = MusicState.buildActionJson(action, seq, ts);
        actionWriter.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    FileOutputStream fos = new FileOutputStream(actionTmpFile, false);
                    fos.write(json.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                    fos.close();
                    actionTmpFile.renameTo(actionFile);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void applyImmersiveMode() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    private void applyBrightness(float level) {
        currentBrightness = level;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = level;
        getWindow().setAttributes(lp);
    }

    private void goLauncherHome() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(home);
    }

    // ==================== 核心画布引擎（Folia 原生移植 · 零每帧对象分配） ====================

    private final class MusicDeckView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF posterBoundsRect = new RectF();
        private final RectF tempRect = new RectF();
        private final RectF arcRect = new RectF();
        private final RectF animRect = new RectF();
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private final Path clipPath = new Path();
        private final Path iconPath = new Path();
        private final Path wavePath = new Path();
        private final Matrix shaderMatrix = new Matrix();

        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        private final Typeface tfMono = Typeface.create("monospace", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);

        // 顶栏极简悬浮热区（y: 8..42，中间留白展现极光底色）
        private final RectF tabWallRect = new RectF(16f, 10f, 76f, 40f);
        private final RectF tabStageRect = new RectF(78f, 10f, 138f, 40f);
        private final RectF tabPlaylistsRect = new RectF(140f, 10f, 200f, 40f);
        private final RectF btnZoomPill = new RectF(390f, 10f, 440f, 40f);
        private final RectF btnFocusCurrent = new RectF(446f, 10f, 480f, 40f);
        private final RectF btnLightsOut = new RectF(488f, 10f, 522f, 40f);
        private final RectF btnModeSwitch = new RectF(530f, 10f, 610f, 40f);
        private final RectF btnAccount = new RectF(618f, 10f, 722f, 40f);
        private final RectF btnClockMenu = new RectF(728f, 8f, 786f, 42f);

        // 无界画廊视口（取消笨重底栏，全幅 384px 高铺满安全区）
        private final RectF wallViewportRect = new RectF(16f, 48f, 784f, 434f);

        // 展开 6x6 海报内的动态无框控件热区（每帧随展开卡屏幕位置更新）
        private final RectF expOpenStageHit = new RectF();
        private final RectF expPlayBtnHit = new RectF();
        private final RectF expPrevBtnHit = new RectF();
        private final RectF expNextBtnHit = new RectF();
        private final RectF expVolDownHit = new RectF();
        private final RectF expVolUpHit = new RectF();
        private final RectF expSeekHit = new RectF();

        // 沉浸舞台（Sleeve + Peek Vinyl + 5 行流光歌词）热区
        private final RectF sleeveRect = new RectF(38f, 72f, 218f, 252f);
        private final RectF stageSeekHit = new RectF(38f, 326f, 294f, 366f);
        private final RectF stageVolDown = new RectF(36f, 376f, 82f, 422f);
        private final RectF stagePrev = new RectF(90f, 376f, 136f, 422f);
        private final RectF stageToggle = new RectF(144f, 370f, 202f, 428f);
        private final RectF stageNext = new RectF(210f, 376f, 256f, 422f);
        private final RectF stageVolUp = new RectF(264f, 376f, 310f, 422f);
        private final RectF stageLyricsArea = new RectF(332f, 68f, 776f, 426f);
        private final RectF[] stageLyricRowHits = new RectF[]{
                new RectF(), new RectF(), new RectF(), new RectF(),
                new RectF(), new RectF(), new RectF()
        };
        private final int[] stageLyricRowIndices = new int[]{-1, -1, -1, -1, -1, -1, -1};

        // 曲库画廊热区
        private final RectF plTabRecommend = new RectF(16f, 54f, 122f, 88f);
        private final RectF plTabMine = new RectF(132f, 54f, 260f, 88f);
        private final RectF plActionRefresh = new RectF(684f, 54f, 784f, 88f);
        private final RectF plGridViewport = new RectF(16f, 98f, 784f, 434f);

        // 模态浮层热区（扫码 / 账号 / 快捷设置）
        private final RectF modalCardRect = new RectF(108f, 68f, 692f, 418f);
        private final RectF qrBoxRect = new RectF(138f, 114f, 362f, 338f);
        private final RectF qrChQqRect = new RectF(394f, 134f, 524f, 174f);
        private final RectF qrChWxRect = new RectF(534f, 134f, 664f, 174f);
        private final RectF qrRefreshBtn = new RectF(394f, 322f, 524f, 366f);
        private final RectF qrCloseBtn = new RectF(534f, 322f, 664f, 366f);
        private final RectF accSyncBtn = new RectF(154f, 294f, 314f, 344f);
        private final RectF accSwitchBtn = new RectF(328f, 294f, 488f, 344f);
        private final RectF accLogoutBtn = new RectF(502f, 294f, 646f, 344f);
        private final RectF accCloseBtn = new RectF(636f, 84f, 678f, 122f);

        // 自定义毛玻璃快捷控制面板热区（替代系统白框弹窗）
        private final RectF setVolDownBtn = new RectF(160f, 146f, 232f, 194f);
        private final RectF setVolUpBtn = new RectF(568f, 146f, 640f, 194f);
        private final RectF setBriLowBtn = new RectF(160f, 224f, 308f, 272f);
        private final RectF setBriMidBtn = new RectF(326f, 224f, 474f, 272f);
        private final RectF setBriHighBtn = new RectF(492f, 224f, 640f, 272f);
        private final RectF setRefreshBtn = new RectF(160f, 306f, 388f, 356f);
        private final RectF setHomeBtn = new RectF(412f, 306f, 640f, 356f);

        // 预建可复用 Shaders（全程零每帧 new）
        private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.US);
        private final LinearGradient bgGrad = new LinearGradient(0f, 0f, BASE_W, BASE_H, 0xFF08090F, 0xFF0D1119, Shader.TileMode.CLAMP);
        // 歌词栏的极轻压暗：只在右半屏起一层 0→0x1C 的连续渐变，
        // 铺得足够宽所以看不到任何边界，但又足以把白字从亮背景里托出来。
        private final LinearGradient stageLyricScrim = new LinearGradient(
                240f, 0f, BASE_W, 0f,
                new int[]{0x00000000, 0x0A000000, 0x1C000000},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP
        );
        private final RadialGradient vignetteShader = new RadialGradient(
                400f, 240f, 760f,
                new int[]{0x00000000, 0x00000000, 0x1403050A, 0x3003050A},
                new float[]{0f, 0.55f, 0.85f, 1f},
                Shader.TileMode.CLAMP
        );
        private final LinearGradient posterBottomShade = new LinearGradient(
                0f, 0f, 0f, 100f,
                new int[]{0x00000000, 0x5504060A, 0xEB04060A},
                new float[]{0f, 0.44f, 1f},
                Shader.TileMode.CLAMP
        );
        private final LinearGradient expandedBottomShade = new LinearGradient(
                0f, 0f, 0f, 100f,
                new int[]{0x00000000, 0x5004060B, 0xBA04060B, 0xE804060B},
                new float[]{0f, 0.35f, 0.70f, 1f},
                Shader.TileMode.CLAMP
        );
        private final LinearGradient expandedSideShade = new LinearGradient(
                0f, 0f, 100f, 0f,
                new int[]{0xCC04060B, 0x6604060B, 0x0804060B},
                new float[]{0f, 0.54f, 1f},
                Shader.TileMode.CLAMP
        );
        private final LinearGradient lyricSweepGrad = new LinearGradient(
                0f, 0f, 100f, 0f,
                new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0x68D8E0F0},
                new float[]{0f, 0.76f, 1f},
                Shader.TileMode.CLAMP
        );
        /** 逐字扫光的「擦除前沿」渐变：已唱段纯白，前沿之后完全透明，避免二次覆盖压暗底色。 */
        private final LinearGradient lyricWipeGrad = new LinearGradient(
                0f, 0f, 100f, 0f,
                new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.30f, 1f},
                Shader.TileMode.CLAMP
        );
        private final SweepGradient unitDiscSheen = new SweepGradient(
                0f, 0f,
                new int[]{0x00FFFFFF, 0x24FFFFFF, 0x00FFFFFF, 0x1AFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.14f, 0.30f, 0.66f, 1f}
        );

        // Monet Drift 单位圆极光缓存
        private RadialGradient cachedBlobPri = null;
        private RadialGradient cachedBlobSec = null;
        private int cachedPriColor = 0;
        private int cachedSecColor = 0;

        // Apple Music 式「封面流体」背景：封面亮度图 × 主副色重新上色，再叠两份错位副本
        private Bitmap auraTexA = null;
        private Bitmap auraTexB = null;
        private Bitmap auraSourceRef = null;
        private BitmapShader auraShaderA = null;
        private BitmapShader auraShaderB = null;
        private final Paint auraPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final float[] auraLum = new float[96 * 96];
        private final int[] auraPhoto = new int[96 * 96];
        private final int[] auraPxBuf = new int[96 * 96];
        private int auraBuiltPri = 0;
        private int auraBuiltSec = 0;
        private final LinearGradient auraShade = new LinearGradient(
                0f, 0f, 0f, BASE_H,
                new int[]{0x2406080E, 0x2C060810, 0x3405060C},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP
        );
        // 只压在歌词一侧的横向暗幕：左边留给封面色彩，右边保证文字对比度
        private final LinearGradient auraShadeH = new LinearGradient(
                0f, 0f, BASE_W, 0f,
                new int[]{0x0005060C, 0x0805060C, 0x1405060C, 0x2405060C},
                new float[]{0f, 0.32f, 0.66f, 1f},
                Shader.TileMode.CLAMP
        );

        private Bitmap pcCoverBitmap = null;
        private BitmapShader pcCoverShader = null;
        private String loadedPcCoverKey = "";

        private Bitmap cachedHeroBitmapRef = null;
        private BitmapShader cachedHeroShader = null;

        private final Runnable coverReadyInvalidator = new Runnable() {
            @Override
            public void run() {
                invalidate();
            }
        };

        // 展开块（12 槽位）齿轮让位平滑插值缓冲与世界坐标复用缓冲（零对象分配）
        private final float[] expFromL = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expFromT = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expFromR = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expFromB = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expToL = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expToT = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expToR = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] expToB = new float[RecordWallLayout.SLOTS_PER_BLOCK];
        private final float[] tileWorldBuf = new float[4];

        private int expandedBlockCol = 0;
        private int expandedBlockRow = 0;
        private int expandedSlot = -1;
        private long reflowStartMs = 0L;
        private long expandRevealStartMs = 0L;
        private long waveStartMs = 0L;

        // 动效状态
        private float discAngleDeg = 0f;
        private float vinylPeekProgress = 0f;
        private float lightsOutAnim = 0f;
        private int smoothPriColor = 0xFF38BDF8;
        private int smoothSecColor = 0xFF6366F1;
        private int lastLyricActiveIdx = -2;
        // 歌词滚动锚点（以"行号"为单位，可为小数）：弹性缓动 + 连续字号插值，做出上下滑动的过场
        private float lyricAnchor = -1f;
        private float lyricAnchorVel = 0f;
        private float lyricAnchorTarget = -1f;
        private long lastStepMs = 0L;
        private String pressedAction = "";
        private long pressedUntilMs = 0L;

        // 无限二维画廊相机 (camX, camY, camScale) + 平滑飞移 + 双指缩放
        private float camX = WALL_ORIGIN_X;
        private float camY = WALL_ORIGIN_Y;
        private float camScale = 1.0f;
        private float camVelX = 0f;
        private float camVelY = 0f;
        private boolean camAnimActive = false;
        private long camAnimStartMs = 0L;
        private float camFromX = WALL_ORIGIN_X;
        private float camFromY = WALL_ORIGIN_Y;
        private float camFromScale = 1.0f;
        private float camToX = WALL_ORIGIN_X;
        private float camToY = WALL_ORIGIN_Y;
        private float camToScale = 1.0f;

        private float playlistScrollX = 0f;
        private float playlistVelocityX = 0f;

        private final ScaleGestureDetector scaleDetector;
        private boolean isPinching = false;
        private long pinchCooldownUntilMs = 0L;
        private VelocityTracker velocityTracker = null;
        private float downX = 0f;
        private float downY = 0f;
        private float lastMoveX = 0f;
        private float lastMoveY = 0f;
        private boolean isDragging = false;
        private boolean draggingStageSeek = false;
        private boolean draggingPosterSeek = false;
        private final int touchSlop;

        MusicDeckView(Activity activity) {
            super(activity);
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            borderPaint.setStyle(Paint.Style.STROKE);
            scaleDetector = new ScaleGestureDetector(activity, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScaleBegin(ScaleGestureDetector detector) {
                    if (overlayMode != OVERLAY_NONE || playMode != MODE_LOCAL || activeTab != TAB_WALL) {
                        return false;
                    }
                    isPinching = true;
                    isDragging = false;
                    camAnimActive = false;
                    camVelX = 0f;
                    camVelY = 0f;
                    return true;
                }

                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    if (!isPinching) {
                        return false;
                    }
                    float fx = detector.getFocusX() * (BASE_W / Math.max(1, getWidth()));
                    float fy = detector.getFocusY() * (BASE_H / Math.max(1, getHeight()));
                    float factor = detector.getScaleFactor();
                    if (!Float.isFinite(factor) || factor <= 0f) {
                        return false;
                    }
                    float nextScale = clampScale(camScale * factor);
                    float ratio = nextScale / Math.max(0.01f, camScale);
                    camX = fx - (fx - camX) * ratio;
                    camY = fy - (fy - camY) * ratio;
                    camScale = nextScale;
                    invalidate();
                    return true;
                }

                @Override
                public void onScaleEnd(ScaleGestureDetector detector) {
                    isPinching = false;
                    pinchCooldownUntilMs = System.currentTimeMillis() + 180L;
                    scheduleImmediateTick();
                }
            });
            syncPcCoverFromState();
        }

        private float clampScale(float s) {
            return Math.max(SCALE_MIN, Math.min(SCALE_MAX, s));
        }

        void onNewPlaylistApplied() {
            camX = WALL_ORIGIN_X;
            camY = WALL_ORIGIN_Y;
            camScale = 1.0f;
            camVelX = 0f;
            camVelY = 0f;
            camAnimActive = false;
            expandedBlockCol = 0;
            expandedBlockRow = 0;
            expandedSlot = -1;
            expandedSongIndex = -1;
            reflowStartMs = 0L;
            waveStartMs = System.currentTimeMillis();
        }

        /**
         * 触发具体二维块 (targetBlockCol, targetBlockRow, targetSlot) 的 6x6 齿轮展开/收起，并平滑飞移二维相机居中。
         */
        void triggerWallReflowInstance(
                int targetBlockCol,
                int targetBlockRow,
                int targetSlot,
                int targetSongIdx,
                boolean autoCenter) {
            RecordWallLayout.InfiniteGeometry geom = infiniteGeometry;
            if (geom == null || geom.totalEntries <= 0) {
                return;
            }
            long now = System.currentTimeMillis();
            boolean sameBlock = (targetBlockCol == expandedBlockCol && targetBlockRow == expandedBlockRow);
            float curProgress = computeReflowProgress(now);

            // 若原本有展开块且当前在同块内切换，保留实时插值起点；否则以当前块静止布局为起点
            int prevExpSlotForBlock = sameBlock ? expandedSlot : -1;
            RecordWallLayout.BlockSlot[] fromSlots = sameBlock && reflowStartMs > 0L && curProgress < 0.999f
                    ? null : geom.getBlockSlotsAt(targetBlockCol, targetBlockRow, prevExpSlotForBlock);

            for (int i = 0; i < RecordWallLayout.SLOTS_PER_BLOCK; i++) {
                if (sameBlock && reflowStartMs > 0L && curProgress < 0.999f) {
                    expFromL[i] = lerp(expFromL[i], expToL[i], curProgress);
                    expFromT[i] = lerp(expFromT[i], expToT[i], curProgress);
                    expFromR[i] = lerp(expFromR[i], expToR[i], curProgress);
                    expFromB[i] = lerp(expFromB[i], expToB[i], curProgress);
                } else {
                    geom.computeSlotWorldRect(targetBlockCol, targetBlockRow, fromSlots[i], tileWorldBuf);
                    expFromL[i] = tileWorldBuf[0];
                    expFromT[i] = tileWorldBuf[1];
                    expFromR[i] = tileWorldBuf[2];
                    expFromB[i] = tileWorldBuf[3];
                }
            }

            expandedBlockCol = targetBlockCol;
            expandedBlockRow = targetBlockRow;
            expandedSlot = targetSlot;
            expandedSongIndex = targetSlot >= 0 ? targetSongIdx : -1;

            RecordWallLayout.BlockSlot[] toSlots = geom.getBlockSlotsAt(targetBlockCol, targetBlockRow, targetSlot);
            for (int i = 0; i < RecordWallLayout.SLOTS_PER_BLOCK; i++) {
                geom.computeSlotWorldRect(targetBlockCol, targetBlockRow, toSlots[i], tileWorldBuf);
                expToL[i] = tileWorldBuf[0];
                expToT[i] = tileWorldBuf[1];
                expToR[i] = tileWorldBuf[2];
                expToB[i] = tileWorldBuf[3];
            }

            reflowStartMs = now;
            if (targetSlot >= 0) {
                expandRevealStartMs = now;
                if (autoCenter) {
                    float wCx = (expToL[targetSlot] + expToR[targetSlot]) * 0.5f;
                    float wCy = (expToT[targetSlot] + expToB[targetSlot]) * 0.5f;
                    float desiredScale = camScale < 0.85f ? 1.0f : camScale;
                    animateCameraToCenter(wCx, wCy, desiredScale);
                }
            }
            invalidate();
            scheduleImmediateTick();
        }

        void animateCameraToCenter(float worldCx, float worldCy, float targetScale) {
            float safeScale = clampScale(targetScale);
            camFromX = camX;
            camFromY = camY;
            camFromScale = camScale;
            camToScale = safeScale;
            camToX = wallViewportRect.centerX() - worldCx * safeScale;
            camToY = wallViewportRect.centerY() - worldCy * safeScale;
            camVelX = 0f;
            camVelY = 0f;
            camAnimStartMs = System.currentTimeMillis();
            camAnimActive = true;
            scheduleImmediateTick();
        }

        void zoomAboutViewportCenter(float targetScale) {
            float viewCx = wallViewportRect.centerX();
            float viewCy = wallViewportRect.centerY();
            float worldCx = (viewCx - camX) / Math.max(0.01f, camScale);
            float worldCy = (viewCy - camY) / Math.max(0.01f, camScale);
            animateCameraToCenter(worldCx, worldCy, targetScale);
        }

        private float computeReflowProgress(long nowMs) {
            if (reflowStartMs <= 0L) {
                return 1f;
            }
            float raw = (nowMs - reflowStartMs) / (float) REFLOW_DURATION_MS;
            return RecordWallLayout.easeOutFolia(raw);
        }

        void onLocalPlaybackChanged() {
            if (playMode != MODE_LOCAL) {
                return;
            }
            LocalAudioController.PlayState st = localAudio.getState();
            int idx = localAudio.getCurrentIndex();
            if ((st == LocalAudioController.PlayState.PLAYING || st == LocalAudioController.PlayState.LOADING)
                    && idx >= 0 && idx < wallSongs.size() && idx != expandedSongIndex) {
                RecordWallLayout.InfiniteGeometry geom = infiniteGeometry;
                if (geom != null && geom.totalEntries > 0) {
                    float viewWorldCx = (wallViewportRect.centerX() - camX) / Math.max(0.01f, camScale);
                    float viewWorldCy = (wallViewportRect.centerY() - camY) / Math.max(0.01f, camScale);
                    RecordWallLayout.HitInstance nearest = geom.locateNearestInstance(idx, viewWorldCx, viewWorldCy);
                    if (nearest != null) {
                        triggerWallReflowInstance(nearest.absBlockCol, nearest.absBlockRow, nearest.slotIndex, idx, true);
                    }
                }
            }
        }

        void syncPcCoverFromState() {
            MusicState.Snapshot snap = MusicState.getInstance().getLatest();
            if (snap == null || snap.coverJpeg == null || snap.coverJpeg.length == 0) {
                if (pcCoverBitmap != null) {
                    pcCoverBitmap.recycle();
                    pcCoverBitmap = null;
                    pcCoverShader = null;
                    loadedPcCoverKey = "";
                }
                return;
            }
            if (snap.coverSha256.equals(loadedPcCoverKey) && pcCoverBitmap != null) {
                return;
            }
            Bitmap decoded = CoverCache.decodeBoundedRgb565(snap.coverJpeg, 288);
            if (decoded != null) {
                if (pcCoverBitmap != null) {
                    pcCoverBitmap.recycle();
                }
                pcCoverBitmap = decoded;
                pcCoverShader = new BitmapShader(decoded, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                loadedPcCoverKey = snap.coverSha256;
            }
        }

        boolean stepFrame() {
            long now = System.currentTimeMillis();
            if (lastStepMs == 0L) {
                lastStepMs = now;
            }
            float dt = Math.min(0.12f, Math.max(0.008f, (now - lastStepMs) / 1000f));
            lastStepMs = now;

            boolean playing = isCurrentlyPlaying(now);
            float targetPeek = playing ? 1f : 0.22f;
            vinylPeekProgress += (targetPeek - vinylPeekProgress) * Math.min(1f, dt * 7.5f);
            if (Math.abs(targetPeek - vinylPeekProgress) < 0.008f) {
                vinylPeekProgress = targetPeek;
            }
            if (playing) {
                discAngleDeg = (discAngleDeg + 20f * dt) % 360f;
            }

            // 熄灯聚光平滑过渡
            float targetLights = (playMode == MODE_LOCAL && activeTab == TAB_WALL && lightsOutMode) ? 1f : 0f;
            lightsOutAnim += (targetLights - lightsOutAnim) * Math.min(1f, dt * 9f);
            if (Math.abs(targetLights - lightsOutAnim) < 0.008f) {
                lightsOutAnim = targetLights;
            }

            // 歌词滚动：锚点弹性缓动。切行时整排歌词连续上/下滑，字号与透明度同步插值，
            // 而不是"瞬间跳一行 + 小幅回弹"。
            int targetLyric = -1;
            if (playMode == MODE_LOCAL) {
                List<MusicModels.LyricLine> lyrics = localAudio.getCurrentLyrics();
                targetLyric = MusicModels.findActiveLyricIndex(lyrics, localAudio.getCurrentPositionMs());
            } else {
                MusicState.Snapshot snap = MusicState.getInstance().getLatest();
                if (snap != null && snap.lyrics != null && !snap.lyrics.isEmpty()) {
                    int posMs = (int) (MusicState.getInstance().computeDisplayPositionSec(now) * 1000f);
                    targetLyric = MusicModels.findActiveLyricIndex(snap.lyrics, posMs);
                }
            }
            if (targetLyric >= 0) {
                // 拖动进度导致跨多行跳转时直接落位，避免弹簧长距离飞行
                if (lyricAnchor < 0f || Math.abs(targetLyric - lyricAnchor) > 3.5f) {
                    lyricAnchor = targetLyric;
                    lyricAnchorVel = 0f;
                }
                lyricAnchorTarget = targetLyric;
                float acc = (lyricAnchorTarget - lyricAnchor) * 210f - lyricAnchorVel * 29f;
                lyricAnchorVel += acc * dt;
                lyricAnchor += lyricAnchorVel * dt;
                if (Math.abs(lyricAnchorTarget - lyricAnchor) < 0.0015f && Math.abs(lyricAnchorVel) < 0.01f) {
                    lyricAnchor = lyricAnchorTarget;
                    lyricAnchorVel = 0f;
                }
                lastLyricActiveIdx = targetLyric;
            } else {
                lyricAnchor = -1f;
                lyricAnchorVel = 0f;
                lyricAnchorTarget = -1f;
            }

            // 主题色彩丝滑流转
            int[] targetColors = resolveTargetAuraColors();
            smoothPriColor = lerpColor(smoothPriColor, targetColors[0], Math.min(1f, dt * 3.8f));
            smoothSecColor = lerpColor(smoothSecColor, targetColors[1], Math.min(1f, dt * 3.8f));

            // 无限二维相机飞移 & 物理惯性阻尼
            boolean wallMoving = false;
            if (camAnimActive && !isDragging && !isPinching) {
                float raw = (now - camAnimStartMs) / (float) CAM_PAN_DURATION_MS;
                if (raw >= 1f) {
                    camX = camToX;
                    camY = camToY;
                    camScale = camToScale;
                    camAnimActive = false;
                } else {
                    float p = RecordWallLayout.easeOutFolia(raw);
                    camX = lerp(camFromX, camToX, p);
                    camY = lerp(camFromY, camToY, p);
                    camScale = lerp(camFromScale, camToScale, p);
                    wallMoving = true;
                }
            } else if (!isDragging && !isPinching && (Math.abs(camVelX) > 6f || Math.abs(camVelY) > 6f)) {
                camX += camVelX * dt;
                camY += camVelY * dt;
                camVelX *= 0.90f;
                camVelY *= 0.90f;
                if (Math.hypot(camVelX, camVelY) <= 8f) {
                    camVelX = 0f;
                    camVelY = 0f;
                } else {
                    wallMoving = true;
                }
            }

            // 曲库惯性滑行
            float maxPlScroll = computePlaylistMaxScroll();
            boolean plMoving = false;
            if (!isDragging && Math.abs(playlistVelocityX) > 8f) {
                playlistScrollX -= playlistVelocityX * dt;
                playlistVelocityX *= 0.91f;
                if (playlistScrollX < 0f) {
                    playlistScrollX = 0f;
                    playlistVelocityX = 0f;
                } else if (playlistScrollX > maxPlScroll) {
                    playlistScrollX = maxPlScroll;
                    playlistVelocityX = 0f;
                } else {
                    plMoving = true;
                }
            }

            boolean reflowing = reflowStartMs > 0L && (now - reflowStartMs) < (REFLOW_DURATION_MS + 120L);
            boolean waving = waveStartMs > 0L && (now - waveStartMs) < 950L;

            return playing
                    || reflowing
                    || waving
                    || wallMoving
                    || plMoving
                    || Math.abs(lyricAnchorVel) > 0.015f
                    || (lyricAnchorTarget >= 0f && Math.abs(lyricAnchorTarget - lyricAnchor) > 0.004f)
                    || now < pressedUntilMs
                    || Math.abs(targetPeek - vinylPeekProgress) >= 0.01f
                    || Math.abs(targetLights - lightsOutAnim) >= 0.01f
                    || stageBackdropAnimating();
        }

        /** 舞台可见时封面流体背景一直在缓慢流动，需要保持逐帧重绘。 */
        private boolean stageBackdropAnimating() {
            return (playMode == MODE_PC || activeTab == TAB_STAGE) && auraTexA != null;
        }

        private boolean isCurrentlyPlaying(long nowMs) {
            if (playMode == MODE_LOCAL) {
                return localAudio.getState() == LocalAudioController.PlayState.PLAYING;
            }
            MusicState.Snapshot snap = MusicState.getInstance().getLatest();
            return snap != null && "Playing".equals(snap.status) && !MusicState.getInstance().isStale(nowMs);
        }

        /**
         * 封面取色只保留色相；饱和度与明度锁在同一档，避免不同封面的整体明暗氛围忽亮忽暗。
         * 灰度封面给一个低饱和冷调，避免纯灰把背景拖成一片死黑。
         */
        private int normalizeAura(int color, float hueShiftDeg) {
            float[] hsv = new float[3];
            Color.colorToHSV(color, hsv);
            float h = hsv[0];
            float s = hsv[1];
            if (s < 0.05) {
                h = 210f;                 // 真正无彩色封面：退回冷蓝基调
                s = 0.34f;
            } else {
                s = Math.max(0.45f, Math.min(0.75f, s));
            }
            h = (h + hueShiftDeg + 360f) % 360f;
            float v = 0.68f;              // 统一明度档位
            return Color.HSVToColor(new float[]{h, s, v});
        }

        /**
         * 主色用封面第一主色调的色相，副色优先用封面的第二主色调；
         * 两者色相太接近时按 +42° 补出层次，保证两团流光始终有对比。
         */
        /**
         * 背景专用取色：比 UI 强调色更饱和、更亮一档，
         * 因为背景还要再叠暗罩，色浓度会被吃掉一部分。
         */
        private int auraStrong(int color) {
            float[] hsv = new float[3];
            Color.colorToHSV(color, hsv);
            float h = hsv[0];
            float s = hsv[1];
            if (s < 0.05f) {
                h = 210f;
                s = 0.45f;
            } else {
                s = Math.max(0.68f, Math.min(0.92f, s + 0.20f));
            }
            return Color.HSVToColor(new float[]{h, s, 0.78f});
        }

        private int[] buildAuraPair(int primary, int secondary) {
            int p = auraStrong(primary);
            float[] ph = new float[3];
            Color.colorToHSV(p, ph);
            if (secondary != 0) {
                int sNorm = auraStrong(secondary);
                float[] sh = new float[3];
                Color.colorToHSV(sNorm, sh);
                float dh = Math.abs(ph[0] - sh[0]);
                dh = Math.min(dh, 360f - dh);
                // 两个色相太近（比如封面只有砖红 + 橄榄）会混成一坨泥色，
                // 这种情况把副色推到主色的补角一侧，换来真正可辨的双色流光。
                if (dh >= 60f) {
                    return new int[]{p, sNorm};
                }
                return new int[]{p, Color.HSVToColor(new float[]{(ph[0] + 68f) % 360f, Math.max(0.66f, ph[1] * 0.95f), 0.82f})};
            }
            return new int[]{p, auraStrong(Color.HSVToColor(new float[]{(ph[0] + 42f) % 360f, ph[1], 0.78f}))};
        }

        private int[] resolveTargetAuraColors() {
            if (playMode == MODE_PC) {
                MusicState.Snapshot snap = MusicState.getInstance().getLatest();
                int acc = snap == null ? 0xFF38BDF8 : snap.accentColorArgb;
                int sec = snap == null ? 0 : snap.secondaryColorArgb;
                return buildAuraPair(acc, sec);
            }
            MusicModels.SongItem cur = localAudio.getCurrentSong();
            if (cur != null) {
                CoverCache.CoverEntry e = coverCache.getOrRequestWall(cur.cacheKey(), cur.coverUrl, coverReadyInvalidator);
                if (e != null) {
                    return buildAuraPair(e.primaryArgb, e.secondaryArgb);
                }
            }
            return buildAuraPair(0xFF38BDF8, 0);
        }

        // ==================== 触摸事件分发 ====================

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (overlayMode == OVERLAY_NONE && playMode == MODE_LOCAL && activeTab == TAB_WALL) {
                scaleDetector.onTouchEvent(event);
            }
            float sx = event.getX() * (BASE_W / Math.max(1, getWidth()));
            float sy = event.getY() * (BASE_H / Math.max(1, getHeight()));

            if (isPinching || scaleDetector.isInProgress() || event.getPointerCount() > 1) {
                isDragging = false;
                draggingStageSeek = false;
                draggingPosterSeek = false;
                if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() == 2) {
                    int remainIdx = event.getActionIndex() == 0 ? 1 : 0;
                    lastMoveX = event.getX(remainIdx) * (BASE_W / Math.max(1, getWidth()));
                    lastMoveY = event.getY(remainIdx) * (BASE_H / Math.max(1, getHeight()));
                    downX = lastMoveX;
                    downY = lastMoveY;
                }
                return true;
            }

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = sx;
                    downY = sy;
                    lastMoveX = sx;
                    lastMoveY = sy;
                    isDragging = false;
                    draggingStageSeek = false;
                    draggingPosterSeek = false;
                    camAnimActive = false;
                    camVelX = 0f;
                    camVelY = 0f;
                    playlistVelocityX = 0f;

                    if (velocityTracker != null) {
                        velocityTracker.recycle();
                    }
                    velocityTracker = VelocityTracker.obtain();
                    velocityTracker.addMovement(event);

                    if (overlayMode == OVERLAY_NONE && playMode == MODE_LOCAL) {
                        if (activeTab == TAB_STAGE && stageSeekHit.contains(sx, sy)) {
                            draggingStageSeek = true;
                            seekFromRect(sx, stageSeekHit.left, stageSeekHit.right);
                        } else if (activeTab == TAB_WALL && expandedSlot >= 0 && expSeekHit.contains(sx, sy)) {
                            draggingPosterSeek = true;
                            seekFromRect(sx, expSeekHit.left, expSeekHit.right);
                        }
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (System.currentTimeMillis() < pinchCooldownUntilMs) {
                        lastMoveX = sx;
                        lastMoveY = sy;
                        return true;
                    }
                    if (velocityTracker != null) {
                        velocityTracker.addMovement(event);
                    }
                    if (draggingStageSeek) {
                        seekFromRect(sx, stageSeekHit.left, stageSeekHit.right);
                        invalidate();
                        return true;
                    }
                    if (draggingPosterSeek) {
                        seekFromRect(sx, expSeekHit.left, expSeekHit.right);
                        invalidate();
                        return true;
                    }
                    if (!isDragging && Math.hypot(sx - downX, sy - downY) > touchSlop) {
                        isDragging = true;
                    }
                    if (isDragging && overlayMode == OVERLAY_NONE) {
                        float dx = sx - lastMoveX;
                        float dy = sy - lastMoveY;
                        if (playMode == MODE_LOCAL && activeTab == TAB_WALL && wallViewportRect.contains(downX, downY)) {
                            camX += dx;
                            camY += dy;
                            invalidate();
                        } else if (playMode == MODE_LOCAL && activeTab == TAB_PLAYLISTS && plGridViewport.contains(downX, downY)) {
                            float maxS = computePlaylistMaxScroll();
                            playlistScrollX = Math.max(0f, Math.min(maxS, playlistScrollX - dx));
                            invalidate();
                        }
                    }
                    lastMoveX = sx;
                    lastMoveY = sy;
                    return true;

                case MotionEvent.ACTION_UP:
                    if (draggingStageSeek || draggingPosterSeek) {
                        draggingStageSeek = false;
                        draggingPosterSeek = false;
                        recycleTracker();
                        return true;
                    }
                    if (System.currentTimeMillis() < pinchCooldownUntilMs) {
                        isDragging = false;
                        recycleTracker();
                        return true;
                    }
                    if (isDragging) {
                        if (velocityTracker != null && overlayMode == OVERLAY_NONE) {
                            velocityTracker.computeCurrentVelocity(1000, 3200f);
                            float vx = velocityTracker.getXVelocity() * (BASE_W / Math.max(1, getWidth()));
                            float vy = velocityTracker.getYVelocity() * (BASE_H / Math.max(1, getHeight()));
                            if (playMode == MODE_LOCAL && activeTab == TAB_WALL) {
                                camVelX = vx;
                                camVelY = vy;
                            } else if (playMode == MODE_LOCAL && activeTab == TAB_PLAYLISTS) {
                                playlistVelocityX = vx;
                            }
                        }
                        isDragging = false;
                        recycleTracker();
                        scheduleImmediateTick();
                        return true;
                    }
                    recycleTracker();
                    handleTap(sx, sy);
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    isDragging = false;
                    isPinching = false;
                    draggingStageSeek = false;
                    draggingPosterSeek = false;
                    recycleTracker();
                    return true;

                default:
                    return super.onTouchEvent(event);
            }
        }

        private void recycleTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        private void seekFromRect(float sx, float left, float right) {
            int dur = localAudio.getDurationMs();
            if (dur <= 0 || right <= left) {
                return;
            }
            float ratio = Math.max(0f, Math.min(1f, (sx - left) / (right - left)));
            localAudio.seekToMs(Math.round(dur * ratio));
        }

        private void handleTap(float sx, float sy) {
            // 1. 模态浮层优先
            if (overlayMode == OVERLAY_QR) {
                if (qrChQqRect.contains(sx, sy) && !"qq".equals(qrChannel)) {
                    openQrLoginOverlay("qq");
                } else if (qrChWxRect.contains(sx, sy) && !"wechat".equals(qrChannel)) {
                    openQrLoginOverlay("wechat");
                } else if (qrRefreshBtn.contains(sx, sy) || (qrExpired && qrBoxRect.contains(sx, sy))) {
                    refreshQrCode();
                } else if (qrCloseBtn.contains(sx, sy) || !modalCardRect.contains(sx, sy)) {
                    closeOverlay();
                }
                return;
            }
            if (overlayMode == OVERLAY_ACCOUNT) {
                if (accSyncBtn.contains(sx, sy)) {
                    closeOverlay();
                    loadUserLibraryAndDefaultWall();
                } else if (accSwitchBtn.contains(sx, sy)) {
                    openQrLoginOverlay("qq");
                } else if (accLogoutBtn.contains(sx, sy)) {
                    qqClient.logout();
                    userProfile = qqClient.getSavedProfile();
                    userPlaylists = Collections.emptyList();
                    closeOverlay();
                    playlistSourceTab = PL_SOURCE_RECOMMEND;
                    bootstrapMusicLibrary();
                    localAudio.showToast("已退出 QQ 音乐登录", 2400L);
                } else if (accCloseBtn.contains(sx, sy) || !modalCardRect.contains(sx, sy)) {
                    closeOverlay();
                }
                return;
            }
            if (overlayMode == OVERLAY_SETTINGS) {
                if (setVolDownBtn.contains(sx, sy)) {
                    localAudio.adjustVolume(-1);
                    invalidate();
                } else if (setVolUpBtn.contains(sx, sy)) {
                    localAudio.adjustVolume(1);
                    invalidate();
                } else if (setBriLowBtn.contains(sx, sy)) {
                    applyBrightness(0.16f);
                    invalidate();
                } else if (setBriMidBtn.contains(sx, sy)) {
                    applyBrightness(0.55f);
                    invalidate();
                } else if (setBriHighBtn.contains(sx, sy)) {
                    applyBrightness(0.95f);
                    invalidate();
                } else if (setRefreshBtn.contains(sx, sy)) {
                    closeOverlay();
                    bootstrapMusicLibrary();
                } else if (setHomeBtn.contains(sx, sy)) {
                    closeOverlay();
                    goLauncherHome();
                } else if (accCloseBtn.contains(sx, sy) || !modalCardRect.contains(sx, sy)) {
                    closeOverlay();
                }
                return;
            }

            // 2. 顶部极简栏
            if (btnClockMenu.contains(sx, sy)) {
                overlayMode = OVERLAY_SETTINGS;
                invalidate();
                return;
            }
            if (btnModeSwitch.contains(sx, sy)) {
                if (playMode == MODE_LOCAL) {
                    localAudio.pauseIfPlaying();
                    playMode = MODE_PC;
                    activeTab = TAB_STAGE;
                } else {
                    playMode = MODE_LOCAL;
                }
                invalidate();
                scheduleImmediateTick();
                return;
            }
            if (btnAccount.contains(sx, sy)) {
                if (userProfile != null && userProfile.loggedIn) {
                    overlayMode = OVERLAY_ACCOUNT;
                    invalidate();
                } else {
                    openQrLoginOverlay("qq");
                }
                return;
            }
            if (playMode == MODE_LOCAL && btnZoomPill.contains(sx, sy)) {
                if (activeTab != TAB_WALL) {
                    activeTab = TAB_WALL;
                }
                float nextZoom;
                if (camScale > 1.20f) {
                    nextZoom = 0.60f;
                } else if (camScale < 0.80f) {
                    nextZoom = 1.00f;
                } else {
                    nextZoom = 1.45f;
                }
                zoomAboutViewportCenter(nextZoom);
                return;
            }
            if (playMode == MODE_LOCAL && btnFocusCurrent.contains(sx, sy)) {
                activeTab = TAB_WALL;
                int cur = localAudio.getCurrentIndex();
                RecordWallLayout.InfiniteGeometry geom = infiniteGeometry;
                if (cur >= 0 && cur < wallSongs.size() && geom != null && geom.totalEntries > 0) {
                    float viewWorldCx = (wallViewportRect.centerX() - camX) / Math.max(0.01f, camScale);
                    float viewWorldCy = (wallViewportRect.centerY() - camY) / Math.max(0.01f, camScale);
                    RecordWallLayout.HitInstance nearest = geom.locateNearestInstance(cur, viewWorldCx, viewWorldCy);
                    if (nearest != null) {
                        triggerWallReflowInstance(nearest.absBlockCol, nearest.absBlockRow, nearest.slotIndex, cur, true);
                    }
                }
                return;
            }
            if (playMode == MODE_LOCAL && btnLightsOut.contains(sx, sy)) {
                lightsOutMode = !lightsOutMode;
                if (lightsOutMode && activeTab != TAB_WALL) {
                    activeTab = TAB_WALL;
                }
                if (lightsOutMode && expandedSlot < 0 && localAudio.getCurrentIndex() >= 0) {
                    int cur = localAudio.getCurrentIndex();
                    float viewWorldCx = (wallViewportRect.centerX() - camX) / Math.max(0.01f, camScale);
                    float viewWorldCy = (wallViewportRect.centerY() - camY) / Math.max(0.01f, camScale);
                    RecordWallLayout.HitInstance nearest = infiniteGeometry.locateNearestInstance(cur, viewWorldCx, viewWorldCy);
                    if (nearest != null) {
                        triggerWallReflowInstance(nearest.absBlockCol, nearest.absBlockRow, nearest.slotIndex, cur, true);
                    }
                }
                scheduleImmediateTick();
                return;
            }
            if (tabWallRect.contains(sx, sy)) {
                playMode = MODE_LOCAL;
                activeTab = TAB_WALL;
                invalidate();
                scheduleImmediateTick();
                return;
            }
            if (tabStageRect.contains(sx, sy)) {
                activeTab = TAB_STAGE;
                invalidate();
                scheduleImmediateTick();
                return;
            }
            if (tabPlaylistsRect.contains(sx, sy)) {
                playMode = MODE_LOCAL;
                activeTab = TAB_PLAYLISTS;
                invalidate();
                scheduleImmediateTick();
                return;
            }

            // 3. 视图内点击
            if (playMode == MODE_PC || activeTab == TAB_STAGE) {
                handleStageTap(sx, sy);
            } else if (activeTab == TAB_WALL) {
                handleWallTap(sx, sy);
            } else if (activeTab == TAB_PLAYLISTS) {
                handlePlaylistTap(sx, sy);
            }
        }

        private void handleWallTap(float sx, float sy) {
            if (!wallViewportRect.contains(sx, sy)) {
                return;
            }
            // 先检测展开的 6x6 主角卡内部无框按钮热区
            if (expandedSongIndex >= 0 && expandedSongIndex < wallSongs.size()) {
                if (expOpenStageHit.contains(sx, sy)) {
                    activeTab = TAB_STAGE;
                    invalidate();
                    scheduleImmediateTick();
                    return;
                }
                if (expPlayBtnHit.contains(sx, sy)) {
                    flashButton("toggle");
                    if (localAudio.getCurrentIndex() == expandedSongIndex
                            && (localAudio.getState() == LocalAudioController.PlayState.PLAYING
                            || localAudio.getState() == LocalAudioController.PlayState.PAUSED)) {
                        localAudio.togglePlayPause();
                    } else {
                        localAudio.playIndex(expandedSongIndex, false);
                    }
                    return;
                }
                if (expPrevBtnHit.contains(sx, sy)) {
                    flashButton("prev");
                    localAudio.prev();
                    return;
                }
                if (expNextBtnHit.contains(sx, sy)) {
                    flashButton("next");
                    localAudio.next(false);
                    return;
                }
                if (expVolDownHit.contains(sx, sy)) {
                    flashButton("vol_down");
                    localAudio.adjustVolume(-1);
                    return;
                }
                if (expVolUpHit.contains(sx, sy)) {
                    flashButton("vol_up");
                    localAudio.adjustVolume(1);
                    return;
                }
            }

            // 点击墙面卡片：二维坐标逆变换至无限世界坐标，命中后触发该具体块 6x6 齿轮展开、居中飞移并起播
            float worldX = (sx - camX) / Math.max(0.01f, camScale);
            float worldY = (sy - camY) / Math.max(0.01f, camScale);
            RecordWallLayout.HitInstance hit = infiniteGeometry.hitTestInfinite(
                    worldX, worldY, expandedBlockCol, expandedBlockRow, expandedSlot);
            if (hit != null && hit.songIndex >= 0 && hit.songIndex < wallSongs.size()) {
                boolean sameExpandedInstance = (hit.absBlockCol == expandedBlockCol
                        && hit.absBlockRow == expandedBlockRow
                        && hit.slotIndex == expandedSlot);
                boolean thisPlaying = (localAudio.getCurrentIndex() == hit.songIndex)
                        && (localAudio.getState() == LocalAudioController.PlayState.PLAYING
                        || localAudio.getState() == LocalAudioController.PlayState.LOADING);
                if (sameExpandedInstance) {
                    if (thisPlaying) {
                        triggerWallReflowInstance(hit.absBlockCol, hit.absBlockRow, -1, -1, false);
                    } else {
                        localAudio.playIndex(hit.songIndex, false);
                    }
                } else {
                    triggerWallReflowInstance(hit.absBlockCol, hit.absBlockRow, hit.slotIndex, hit.songIndex, true);
                    if (!thisPlaying) {
                        localAudio.playIndex(hit.songIndex, false);
                    }
                }
            }
        }

        private void handleStageTap(float sx, float sy) {
            // 点击封套切回唱片画廊
            if (playMode == MODE_LOCAL && sleeveRect.contains(sx, sy)) {
                activeTab = TAB_WALL;
                int cur = localAudio.getCurrentIndex();
                if (cur >= 0 && (expandedSlot < 0 || cur != expandedSongIndex)) {
                    float viewWorldCx = (wallViewportRect.centerX() - camX) / Math.max(0.01f, camScale);
                    float viewWorldCy = (wallViewportRect.centerY() - camY) / Math.max(0.01f, camScale);
                    RecordWallLayout.HitInstance nearest = infiniteGeometry.locateNearestInstance(cur, viewWorldCx, viewWorldCy);
                    if (nearest != null) {
                        triggerWallReflowInstance(nearest.absBlockCol, nearest.absBlockRow, nearest.slotIndex, cur, true);
                    }
                } else {
                    invalidate();
                }
                return;
            }

            // 点词跳转（Tap-to-Seek Lyric）
            if (playMode == MODE_LOCAL && stageLyricsArea.contains(sx, sy)) {
                List<MusicModels.LyricLine> lyrics = localAudio.getCurrentLyrics();
                for (int i = 0; i < stageLyricRowHits.length; i++) {
                    int li = stageLyricRowIndices[i];
                    if (li >= 0 && li < lyrics.size() && stageLyricRowHits[i].contains(sx, sy)) {
                        localAudio.seekToMs((int) lyrics.get(li).timeMs);
                        return;
                    }
                }
            }

            String act = null;
            if (stageVolDown.contains(sx, sy)) act = "vol_down";
            else if (stagePrev.contains(sx, sy)) act = "prev";
            else if (stageToggle.contains(sx, sy)) act = "toggle";
            else if (stageNext.contains(sx, sy)) act = "next";
            else if (stageVolUp.contains(sx, sy)) act = "vol_up";
            if (act == null) {
                return;
            }
            flashButton(act);
            if (playMode == MODE_PC) {
                dispatchDeviceAction(act);
            } else {
                if ("vol_down".equals(act)) localAudio.adjustVolume(-1);
                else if ("vol_up".equals(act)) localAudio.adjustVolume(1);
                else if ("prev".equals(act)) localAudio.prev();
                else if ("next".equals(act)) localAudio.next(false);
                else if ("toggle".equals(act)) localAudio.togglePlayPause();
            }
        }

        private void handlePlaylistTap(float sx, float sy) {
            if (plTabRecommend.contains(sx, sy)) {
                playlistSourceTab = PL_SOURCE_RECOMMEND;
                playlistScrollX = 0f;
                invalidate();
                return;
            }
            if (plTabMine.contains(sx, sy)) {
                if (userProfile != null && userProfile.loggedIn) {
                    playlistSourceTab = PL_SOURCE_USER;
                    playlistScrollX = 0f;
                    if (userPlaylists.isEmpty()) {
                        loadUserLibraryAndDefaultWall();
                    } else {
                        invalidate();
                    }
                } else {
                    openQrLoginOverlay("qq");
                }
                return;
            }
            if (plActionRefresh.contains(sx, sy)) {
                if (playlistSourceTab == PL_SOURCE_USER && userProfile != null && userProfile.loggedIn) {
                    loadUserLibraryAndDefaultWall();
                } else {
                    bootstrapMusicLibrary();
                }
                return;
            }
            if (plGridViewport.contains(sx, sy)) {
                List<MusicModels.PlaylistItem> list = activePlaylistList();
                int idx = hitTestPlaylistGrid(list, sx, sy);
                if (idx >= 0 && idx < list.size()) {
                    openPlaylistOnWall(list.get(idx));
                }
            }
        }

        private void flashButton(String act) {
            pressedAction = act;
            pressedUntilMs = System.currentTimeMillis() + 200L;
            invalidate();
            scheduleImmediateTick();
        }

        // ==================== 主绘制管线 ====================

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            canvas.save();
            canvas.scale(w / BASE_W, h / BASE_H);

            long nowMs = System.currentTimeMillis();
            drawMonetDriftBackdrop(canvas, nowMs);
            drawMinimalTopChrome(canvas, nowMs);

            if (playMode == MODE_PC || activeTab == TAB_STAGE) {
                drawStageView(canvas, nowMs);
            } else if (activeTab == TAB_WALL) {
                drawLatticeWallView(canvas, nowMs);
            } else {
                drawPlaylistsGallery(canvas);
            }

            if (overlayMode == OVERLAY_QR) {
                drawQrOverlay(canvas);
            } else if (overlayMode == OVERLAY_ACCOUNT) {
                drawAccountOverlay(canvas);
            } else if (overlayMode == OVERLAY_SETTINGS) {
                drawSettingsOverlay(canvas);
            }

            canvas.restore();
        }

        /**
         * Apple Music 式流体背景：把封面压到 16×16 再放大成 96×96（等效超强高斯模糊），
         * 用两份不同角度/尺度/漂移相位的副本叠出「揉皱的封面」，再压一层固定浓度的暗罩。
         * 因为颜色直接来自封面像素本身、暗罩浓度固定，所以既有封面色彩氛围，明暗又始终一致。
         */
        private void drawMonetDriftBackdrop(Canvas canvas, long nowMs) {
            paint.setAlpha(255);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(bgGrad);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);

            rebuildAuraTextures(currentAuraSource());

            if (auraTexA != null && auraShaderA != null && auraShaderB != null) {
                float tSec = (nowMs % 3600000L) / 1000f;
                // 用固定周期的正弦做主动漂移，保证 10 秒内肉眼就能看出画面在流动
                float driftX = (float) Math.sin(tSec * 0.320f) * 120f
                        + RecordWallLayout.monetDriftNoise(tSec * 0.36f, 12.9898f) * 30f;
                float driftY = (float) Math.cos(tSec * 0.255f) * 68f
                        + RecordWallLayout.monetDriftNoise(tSec * 0.36f, 78.233f) * 22f;
                float rot = (float) Math.sin(tSec * 0.280f) * 16f;
                float scaleA = 11.0f + (float) Math.sin(tSec * 0.205f) * 1.5f;

                auraPaint.setColorFilter(null);
                auraPaint.setStyle(Paint.Style.FILL);

                // 第一层：主封面流场
                canvas.save();
                canvas.translate(BASE_W * 0.5f + driftX, BASE_H * 0.5f + driftY);
                canvas.rotate(rot);
                canvas.scale(scaleA, scaleA * 1.18f);
                auraPaint.setAlpha(255);
                auraPaint.setShader(auraShaderA);
                canvas.drawRect(-190f, -190f, 190f, 190f, auraPaint);
                canvas.restore();

                // 第二层：反向旋转 + 错位，制造「被拧过一遍」的色带；透明度缓慢呼吸，色彩层次随时间变化
                canvas.save();
                canvas.translate(BASE_W * 0.56f - driftX * 0.8f, BASE_H * 0.44f - driftY * 0.9f);
                canvas.rotate(-rot * 1.5f + 34f + (float) Math.sin(tSec * 0.190f) * 11f);
                canvas.scale(14.6f, 14.6f);
                auraPaint.setAlpha(Math.round(96f + 88f * (0.5f + 0.5f * (float) Math.sin(tSec * 0.145f))));
                auraPaint.setShader(auraShaderB);
                canvas.drawRect(-190f, -190f, 190f, 190f, auraPaint);
                canvas.restore();

                // 第三层：副色的巨大柔光，慢速绕行，让画面在暖/冷之间缓慢过渡
                if (cachedBlobSec == null || colorDiff(cachedSecColor, smoothSecColor) > 8) {
                    cachedSecColor = smoothSecColor;
                    int c2 = Color.argb(84, Color.red(cachedSecColor), Color.green(cachedSecColor), Color.blue(cachedSecColor));
                    cachedBlobSec = new RadialGradient(0f, 0f, 1f, c2, 0x00000000, Shader.TileMode.CLAMP);
                }
                float secX = BASE_W * 0.62f + (float) Math.sin(tSec * 0.115f + 1.7f) * 220f;
                float secY = BASE_H * 0.58f + (float) Math.cos(tSec * 0.093f) * 150f;
                shaderMatrix.reset();
                shaderMatrix.setScale(620f, 520f);
                shaderMatrix.postTranslate(secX, secY);
                cachedBlobSec.setLocalMatrix(shaderMatrix);
                auraPaint.setAlpha(255);
                auraPaint.setShader(cachedBlobSec);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, auraPaint);

                // 第四层：主色柔光，横穿画面，负责「一眼能看出在动」
                if (cachedBlobPri == null || colorDiff(cachedPriColor, smoothPriColor) > 8) {
                    cachedPriColor = smoothPriColor;
                    int c1 = Color.argb(122, Color.red(cachedPriColor), Color.green(cachedPriColor), Color.blue(cachedPriColor));
                    cachedBlobPri = new RadialGradient(0f, 0f, 1f, c1, 0x00000000, Shader.TileMode.CLAMP);
                }
                float glowX = BASE_W * 0.45f + (float) Math.sin(tSec * 0.400f) * 320f;
                float glowY = BASE_H * 0.42f + (float) Math.cos(tSec * 0.300f) * 130f;
                shaderMatrix.reset();
                shaderMatrix.setScale(500f, 410f);
                shaderMatrix.postTranslate(glowX, glowY);
                cachedBlobPri.setLocalMatrix(shaderMatrix);
                auraPaint.setAlpha(255);
                auraPaint.setShader(cachedBlobPri);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, auraPaint);

                // 固定浓度暗罩：竖向压整体明暗，横向只压歌词区，保证色彩能露出来
                auraPaint.setColorFilter(null);
                auraPaint.setAlpha(255);
                auraPaint.setShader(auraShade);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, auraPaint);
                auraPaint.setShader(auraShadeH);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, auraPaint);
                auraPaint.setShader(stageLyricScrim);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, auraPaint);
                auraPaint.setShader(null);
            } else {
                if (cachedBlobPri == null || colorDiff(cachedPriColor, smoothPriColor) > 8) {
                    cachedPriColor = smoothPriColor;
                    int c1 = Color.argb(88, Color.red(cachedPriColor), Color.green(cachedPriColor), Color.blue(cachedPriColor));
                    cachedBlobPri = new RadialGradient(0f, 0f, 1f, c1, 0x00000000, Shader.TileMode.CLAMP);
                }
                if (cachedBlobSec == null || colorDiff(cachedSecColor, smoothSecColor) > 8) {
                    cachedSecColor = smoothSecColor;
                    int c2 = Color.argb(74, Color.red(cachedSecColor), Color.green(cachedSecColor), Color.blue(cachedSecColor));
                    cachedBlobSec = new RadialGradient(0f, 0f, 1f, c2, 0x00000000, Shader.TileMode.CLAMP);
                }

                float tSec = (nowMs % 1200000L) / 1000f;
                float dx1 = RecordWallLayout.monetDriftNoise(tSec, 12.9898f) * 95f;
                float dy1 = RecordWallLayout.monetDriftNoise(tSec, 78.233f) * 65f;
                float sc1 = 440f + RecordWallLayout.monetDriftNoise(tSec, 39.425f) * 48f;
                shaderMatrix.reset();
                shaderMatrix.setScale(sc1, sc1 * 0.85f);
                shaderMatrix.postTranslate(185f + dx1, 270f + dy1);
                cachedBlobPri.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(cachedBlobPri);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);

                float dx2 = RecordWallLayout.monetDriftNoise(tSec + 31f, 51.7f) * 105f;
                float dy2 = RecordWallLayout.monetDriftNoise(tSec + 31f, 19.4f) * 70f;
                float sc2 = 410f + RecordWallLayout.monetDriftNoise(tSec + 31f, 93.1f) * 42f;
                shaderMatrix.reset();
                shaderMatrix.setScale(sc2, sc2 * 0.85f);
                shaderMatrix.postTranslate(640f + dx2, 120f + dy2);
                cachedBlobSec.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(cachedBlobSec);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            }

            // 柔和边缘暗角（Vignette）
            paint.setAlpha(255);
            paint.setShader(vignetteShader);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            paint.setShader(null);

            if (lightsOutAnim > 0.01f) {
                paint.setColor(Color.argb(Math.round(155f * lightsOutAnim), 2, 3, 7));
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            }
        }

        private Bitmap currentAuraSource() {
            if (playMode == MODE_PC) {
                return (pcCoverBitmap != null && !pcCoverBitmap.isRecycled()) ? pcCoverBitmap : null;
            }
            MusicModels.SongItem song = localAudio.getCurrentSong();
            if (song == null) {
                return null;
            }
            CoverCache.CoverEntry e = coverCache.getOrRequestWall(song.cacheKey(), song.coverUrl, coverReadyInvalidator);
            if (e != null && e.bitmap != null && !e.bitmap.isRecycled()) {
                return e.bitmap;
            }
            return null;
        }

        /**
         * 重建背景纹理：先把封面压成 18×18 再放大到 96×96 当作「亮度结构图」，
         * 再用主色/副色给这张亮度图上色——这既保留了封面的明暗纹理（Apple 那种揉皱感），
         * 又不会被模糊时的混色洗成灰。
         */
        private void rebuildAuraTextures(Bitmap src) {
            if (src == null || src.isRecycled()) {
                if (auraTexA != null) {
                    auraTexA.recycle();
                    auraTexA = null;
                }
                if (auraTexB != null) {
                    auraTexB.recycle();
                    auraTexB = null;
                }
                auraSourceRef = null;
                auraShaderA = null;
                auraShaderB = null;
                auraBuiltPri = 0;
                auraBuiltSec = 0;
                return;
            }
            boolean coverChanged = src != auraSourceRef || auraTexA == null || auraTexB == null;
            boolean colorChanged = colorDiff(auraBuiltPri, smoothPriColor) > 10
                    || colorDiff(auraBuiltSec, smoothSecColor) > 10;
            if (!coverChanged && !colorChanged) {
                return;
            }

            if (coverChanged) {
                auraSourceRef = src;
                Bitmap tiny = Bitmap.createScaledBitmap(src, 60, 60, true);
                Bitmap soft = Bitmap.createScaledBitmap(tiny, 96, 96, true);
                tiny.recycle();
                int[] px = new int[96 * 96];
                soft.getPixels(px, 0, 96, 0, 0, 96, 96);
                float sum = 0f;
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    float l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f;
                    auraLum[i] = l;
                    sum += l;
                }
                soft.recycle();
                // 亮度归一化：不同封面的平均明度被拉到同一档
                float mean = sum / px.length;
                float gain = Math.max(0.85f, Math.min(1.90f, 0.62f / Math.max(0.06f, mean)));
                for (int i = 0; i < auraLum.length; i++) {
                    auraLum[i] = Math.min(1f, auraLum[i] * gain);
                }
                // 保留封面本身的色彩分布（只做亮度归一再提饱和），
                // 这样流场里既有大块色相变化，也不会出现纯色平涂的「塑料感」。
                float[] chR = new float[px.length];
                float[] chG = new float[px.length];
                float[] chB = new float[px.length];
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    float r = Color.red(c) * gain;
                    float g = Color.green(c) * gain;
                    float b = Color.blue(c) * gain;
                    float l = 0.299f * r + 0.587f * g + 0.114f * b;
                    // 去灰：把颜色从各自的灰轴推开，饱和拉高
                    chR[i] = Math.min(255f, Math.max(0f, l + (r - l) * 1.85f));
                    chG[i] = Math.min(255f, Math.max(0f, l + (g - l) * 1.85f));
                    chB[i] = Math.min(255f, Math.max(0f, l + (b - l) * 1.85f));
                }
                boxBlurLum(chR, 96, 96, 3);
                boxBlurLum(chR, 96, 96, 3);
                boxBlurLum(chR, 96, 96, 3);
                boxBlurLum(chG, 96, 96, 3);
                boxBlurLum(chG, 96, 96, 3);
                boxBlurLum(chG, 96, 96, 3);
                boxBlurLum(chB, 96, 96, 3);
                boxBlurLum(chB, 96, 96, 3);
                boxBlurLum(chB, 96, 96, 3);
                for (int i = 0; i < px.length; i++) {
                    int r = (int) Math.min(255f, chR[i]);
                    int g = (int) Math.min(255f, chG[i]);
                    int b = (int) Math.min(255f, chB[i]);
                    auraPhoto[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
                if (auraTexA != null) {
                    auraTexA.recycle();
                }
                if (auraTexB != null) {
                    auraTexB.recycle();
                }
                // 亮度结构四遍模糊：色块之间只有柔和过渡，没有任何折线或棱角。
                boxBlurLum(auraLum, 96, 96, 3);
                boxBlurLum(auraLum, 96, 96, 3);
                boxBlurLum(auraLum, 96, 96, 3);
                boxBlurLum(auraLum, 96, 96, 4);
                auraTexA = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                auraTexB = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            }

            auraBuiltPri = smoothPriColor;
            auraBuiltSec = smoothSecColor;
            colorizeAura(auraTexA, smoothPriColor, smoothSecColor, 0f);
            colorizeAura(auraTexB, smoothSecColor, smoothPriColor, 0.16f);
            auraShaderA = new BitmapShader(auraTexA, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            auraShaderB = new BitmapShader(auraTexB, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }

        /** 可分离盒式模糊（半径 r，边界夹取）：只作用在 96x96 的亮度图上，代价可以忽略。 */
        private void boxBlurLum(float[] data, int w, int h, int r) {
            float[] tmp = new float[data.length];
            float inv = 1f / (2 * r + 1);
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    float s = 0f;
                    for (int k = -r; k <= r; k++) {
                        int xx = Math.min(w - 1, Math.max(0, x + k));
                        s += data[row + xx];
                    }
                    tmp[row + x] = s * inv;
                }
            }
            for (int x = 0; x < w; x++) {
                for (int y = 0; y < h; y++) {
                    float s = 0f;
                    for (int k = -r; k <= r; k++) {
                        int yy = Math.min(h - 1, Math.max(0, y + k));
                        s += tmp[yy * w + x];
                    }
                    data[y * w + x] = s * inv;
                }
            }
        }

        private void colorizeAura(Bitmap dst, int baseColor, int accentColor, float lift) {
            int br = Color.red(baseColor), bg = Color.green(baseColor), bb = Color.blue(baseColor);
            int ar = Color.red(accentColor), ag = Color.green(accentColor), ab = Color.blue(accentColor);
            int[] out = auraPxBuf;
            for (int i = 0; i < auraLum.length; i++) {
                float l = Math.min(1f, auraLum[i] + lift);
                // 亮度映射：暗部托在 0.40 以上不出黑块，亮部放宽到 1.24，
                // 起伏幅度 0.84，色块因此有明确的明暗层次（柔和来自模糊，而不是靠压缩对比）。
                float k = 0.40f + 0.84f * (float) Math.pow(l, 0.72f);
                // 色相按亮度分层：暗部偏主色，亮部逐步让给副色；
                // 副色权重 46%→66%，主副双色各占半边，避免单一色相糊成一片。
                float hi = Math.max(0f, Math.min(1f, (l - 0.40f) / 0.60f));
                float ta = 0.40f + 0.26f * hi;
                float tb = 0.30f * (1f - 0.40f * hi);
                float tp = 0.16f;
                float wsum = ta + tb + tp;
                ta /= wsum;
                tb /= wsum;
                tp /= wsum;
                int pc = auraPhoto[i];
                float r = (Color.red(pc) * tp + br * tb + ar * ta) * k;
                float g = (Color.green(pc) * tp + bg * tb + ag * ta) * k;
                float b = (Color.blue(pc) * tp + bb * tb + ab * ta) * k;
                // 补铬：封面里大量接近灰的像素会把整片背景拉成「米色雾」，
                // 这里把彩度沿最大通道往外推，保证每块色域都留有可辨的色相。
                float mx = Math.max(r, Math.max(g, b));
                if (mx > 1f) {
                    float mn = Math.min(r, Math.min(g, b));
                    float s = (mx - mn) / mx;
                    if (s < 0.62f) {
                        float boost = Math.min(2.6f, 0.62f / Math.max(0.04f, s));
                        r = mx - (mx - r) * boost;
                        g = mx - (mx - g) * boost;
                        b = mx - (mx - b) * boost;
                    }
                }
                out[i] = 0xFF000000
                        | (Math.max(0, Math.min(255, (int) r)) << 16)
                        | (Math.max(0, Math.min(255, (int) g)) << 8)
                        | Math.max(0, Math.min(255, (int) b));
            }
            dst.setPixels(out, 0, 96, 0, 0, 96, 96);
        }

        private void drawMinimalTopChrome(Canvas canvas, long nowMs) {
            // 左上三段轻玻态导航
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x72111622);
            tempRect.set(16f, 10f, 200f, 40f);
            canvas.drawRoundRect(tempRect, 15f, 15f, paint);
            borderPaint.setStrokeWidth(0.9f);
            borderPaint.setColor(0x18FFFFFF);
            canvas.drawRoundRect(tempRect, 15f, 15f, borderPaint);

            drawNavPill(canvas, tabWallRect, "画廊", playMode == MODE_LOCAL && activeTab == TAB_WALL);
            drawNavPill(canvas, tabStageRect, "沉浸", playMode == MODE_PC || activeTab == TAB_STAGE);
            drawNavPill(canvas, tabPlaylistsRect, "曲库", playMode == MODE_LOCAL && activeTab == TAB_PLAYLISTS);

            // 中间无框呼吸感轻标（显示临时 Toast 或当前歌单名）
            String toast = playMode == MODE_LOCAL ? localAudio.getActiveToast(nowMs) : "";
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(12f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            if (!toast.isEmpty()) {
                textPaint.setColor(0xFFFDE68A);
                canvas.drawText(TextUtils.ellipsize(toast, textPaint, 168f, TextUtils.TruncateAt.END).toString(),
                        212f, 29.5f, textPaint);
            } else {
                textPaint.setColor(0x78C8D0E0);
                String subtitle;
                if (playMode == MODE_PC) {
                    MusicState.Snapshot snap = MusicState.getInstance().getLatest();
                    subtitle = snap != null && !snap.appName.isEmpty() ? snap.appName : "电脑音频同步";
                } else if (libraryLoading) {
                    subtitle = libraryTip;
                } else if (currentPlaylist != null) {
                    subtitle = currentPlaylist.name;
                } else {
                    subtitle = "";
                }
                canvas.drawText(TextUtils.ellipsize(subtitle, textPaint, 168f, TextUtils.TruncateAt.END).toString(),
                        212f, 29.5f, textPaint);
            }

            if (playMode == MODE_LOCAL) {
                // 缩放倍率微胶囊（单手快速切换 0.6x 全景 / 1.0x / 1.45x）
                boolean scaled = Math.abs(camScale - 1.0f) > 0.04f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(scaled ? 0x3338BDF8 : 0x72111622);
                canvas.drawRoundRect(btnZoomPill, 15f, 15f, paint);
                borderPaint.setStrokeWidth(1.0f);
                borderPaint.setColor(scaled ? 0xAA38BDF8 : 0x22FFFFFF);
                canvas.drawRoundRect(btnZoomPill, 15f, 15f, borderPaint);
                textPaint.setTypeface(tfMono);
                textPaint.setTextSize(10.5f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(scaled ? 0xFFE0F2FE : 0xDDD8E0EE);
                canvas.drawText(String.format(Locale.US, "%.1f×", camScale), btnZoomPill.centerX(), btnZoomPill.centerY() + 3.8f, textPaint);

                // 定位当前播放圆钮（Folia LatticeFocusButton 矢量准星）
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x72111622);
                canvas.drawRoundRect(btnFocusCurrent, 15f, 15f, paint);
                borderPaint.setStrokeWidth(1.2f);
                borderPaint.setColor(0x22FFFFFF);
                canvas.drawRoundRect(btnFocusCurrent, 15f, 15f, borderPaint);
                float fcx = btnFocusCurrent.centerX();
                float fcy = btnFocusCurrent.centerY();
                borderPaint.setColor(0xDDD8E0EE);
                canvas.drawCircle(fcx, fcy, 6f, borderPaint);
                paint.setColor(smoothPriColor);
                canvas.drawCircle(fcx, fcy, 2.2f, paint);

                // 熄灯聚光圆钮（月牙光环矢量图标）
                boolean lo = lightsOutMode;
                paint.setColor(lo ? 0x3DF59E0B : 0x72111622);
                canvas.drawRoundRect(btnLightsOut, 15f, 15f, paint);
                borderPaint.setStrokeWidth(1.1f);
                borderPaint.setColor(lo ? 0xCCFBBF24 : 0x22FFFFFF);
                canvas.drawRoundRect(btnLightsOut, 15f, 15f, borderPaint);
                drawCrescentIcon(canvas, btnLightsOut.centerX(), btnLightsOut.centerY(), lo ? 0xFFFDE68A : 0xDDD8E0EE);
            }

            // 本机 / 副屏切换微钮
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x72111622);
            canvas.drawRoundRect(btnModeSwitch, 15f, 15f, paint);
            borderPaint.setStrokeWidth(0.9f);
            borderPaint.setColor(0x18FFFFFF);
            canvas.drawRoundRect(btnModeSwitch, 15f, 15f, borderPaint);
            boolean isLocal = playMode == MODE_LOCAL;
            paint.setColor(0x2EFFFFFF);
            if (isLocal) {
                tempRect.set(btnModeSwitch.left + 2f, btnModeSwitch.top + 2f, btnModeSwitch.centerX(), btnModeSwitch.bottom - 2f);
            } else {
                tempRect.set(btnModeSwitch.centerX(), btnModeSwitch.top + 2f, btnModeSwitch.right - 2f, btnModeSwitch.bottom - 2f);
            }
            canvas.drawRoundRect(tempRect, 13f, 13f, paint);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(11f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(isLocal ? 0xFFFFFFFF : 0x7A9EA6B8);
            canvas.drawText("本机", (btnModeSwitch.left + btnModeSwitch.centerX()) * 0.5f, 29f, textPaint);
            textPaint.setColor(!isLocal ? 0xFFFFFFFF : 0x7A9EA6B8);
            canvas.drawText("副屏", (btnModeSwitch.centerX() + btnModeSwitch.right) * 0.5f, 29f, textPaint);

            // 账号微胶囊
            boolean logged = userProfile != null && userProfile.loggedIn;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(logged ? 0x72112019 : 0x2230D158);
            canvas.drawRoundRect(btnAccount, 15f, 15f, paint);
            borderPaint.setStrokeWidth(0.9f);
            borderPaint.setColor(logged ? 0x5530D158 : 0x8830D158);
            canvas.drawRoundRect(btnAccount, 15f, 15f, borderPaint);
            paint.setColor(0xFF34D399);
            canvas.drawCircle(btnAccount.left + 12f, btnAccount.centerY(), 3.4f, paint);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(11.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF3F4F6);
            String accTxt = logged ? userProfile.nickname : "扫码登录";
            canvas.drawText(TextUtils.ellipsize(accTxt, textPaint, btnAccount.width() - 26f, TextUtils.TruncateAt.END).toString(),
                    btnAccount.left + 20f, 29.5f, textPaint);

            // 右上时钟（轻点打开毛玻璃快捷控制抽屉）
            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(16.5f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xCCCDD5E4);
            canvas.drawText(clockFmt.format(new Date(nowMs)), 782f, 30.5f, textPaint);
        }

        private void drawNavPill(Canvas canvas, RectF r, String label, boolean selected) {
            if (selected) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x32FFFFFF);
                tempRect.set(r.left + 2f, r.top + 2f, r.right - 2f, r.bottom - 2f);
                canvas.drawRoundRect(tempRect, 13f, 13f, paint);
            }
            textPaint.setTypeface(selected ? tfMedium : tfRegular);
            textPaint.setTextSize(12f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(selected ? 0xFFFFFFFF : 0x88B4BECE);
            canvas.drawText(label, r.centerX(), r.centerY() + 4.2f, textPaint);
        }

        private void drawCrescentIcon(Canvas canvas, float cx, float cy, int color) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            canvas.drawCircle(cx, cy, 5.8f, paint);
            paint.setColor(0xFF121622);
            canvas.drawCircle(cx + 2.6f, cy - 1.8f, 4.8f, paint);
        }

        // ==================== 视图 1：无限二维 Folia Lattice 唱片画廊 ====================

        private void drawLatticeWallView(Canvas canvas, long nowMs) {
            expOpenStageHit.setEmpty();
            expPlayBtnHit.setEmpty();
            expPrevBtnHit.setEmpty();
            expNextBtnHit.setEmpty();
            expVolDownHit.setEmpty();
            expVolUpHit.setEmpty();
            expSeekHit.setEmpty();

            List<MusicModels.SongItem> songs = wallSongs;
            RecordWallLayout.InfiniteGeometry geom = infiniteGeometry;
            if (songs.isEmpty() || geom == null || geom.totalEntries <= 0) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(16f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xAA9EA6B8);
                canvas.drawText(libraryLoading ? libraryTip : "轻触左上「曲库」挑选歌单",
                        wallViewportRect.centerX(), wallViewportRect.centerY(), textPaint);
                return;
            }

            float reflowP = computeReflowProgress(nowMs);
            int playingIdx = localAudio.getCurrentIndex();
            boolean isPlaying = localAudio.getState() == LocalAudioController.PlayState.PLAYING;

            // 计算当前相机视口在无限世界中的包围盒（带适量 overscan 防止快速拖拽边缘露出未加载白块）
            float safeScale = Math.max(0.2f, camScale);
            float overscanW = 90f / safeScale;
            float wLeft = (wallViewportRect.left - camX) / safeScale - overscanW;
            float wTop = (wallViewportRect.top - camY) / safeScale - overscanW;
            float wRight = (wallViewportRect.right - camX) / safeScale + overscanW;
            float wBottom = (wallViewportRect.bottom - camY) / safeScale + overscanW;

            int minCol = (int) Math.floor(wLeft / geom.blockWidth);
            int maxCol = (int) Math.floor(wRight / geom.blockWidth);
            int minRow = (int) Math.floor(wTop / geom.blockHeight);
            int maxRow = (int) Math.floor(wBottom / geom.blockHeight);

            canvas.save();
            canvas.clipRect(wallViewportRect);

            int rendered = 0;
            boolean hasDeferredExpanded = false;
            float expScreenL = 0f, expScreenT = 0f, expScreenR = 0f, expScreenB = 0f;
            int expSongIdx = -1;
            int expCols = 6, expRows = 6;

            for (int r = minRow; r <= maxRow && rendered < 140; r++) {
                for (int c = minCol; c <= maxCol && rendered < 140; c++) {
                    boolean isExpBlock = (c == expandedBlockCol && r == expandedBlockRow);
                    int blockExpSlot = isExpBlock ? expandedSlot : -1;
                    RecordWallLayout.BlockSlot[] slots = geom.getBlockSlotsAt(c, r, blockExpSlot);

                    for (int si = 0; si < slots.length && rendered < 140; si++) {
                        int songIdx = geom.resolveSongIndex(c, r, si);
                        if (songIdx < 0 || songIdx >= songs.size()) {
                            continue;
                        }
                        if (isExpBlock && reflowStartMs > 0L && reflowP < 0.999f) {
                            tileWorldBuf[0] = lerp(expFromL[si], expToL[si], reflowP);
                            tileWorldBuf[1] = lerp(expFromT[si], expToT[si], reflowP);
                            tileWorldBuf[2] = lerp(expFromR[si], expToR[si], reflowP);
                            tileWorldBuf[3] = lerp(expFromB[si], expToB[si], reflowP);
                        } else {
                            geom.computeSlotWorldRect(c, r, slots[si], tileWorldBuf);
                        }

                        if (tileWorldBuf[2] < wLeft || tileWorldBuf[0] > wRight
                                || tileWorldBuf[3] < wTop || tileWorldBuf[1] > wBottom) {
                            continue;
                        }

                        float sl = tileWorldBuf[0] * safeScale + camX;
                        float st = tileWorldBuf[1] * safeScale + camY;
                        float sr = tileWorldBuf[2] * safeScale + camX;
                        float sb = tileWorldBuf[3] * safeScale + camY;

                        if (isExpBlock && si == expandedSlot) {
                            hasDeferredExpanded = true;
                            expScreenL = sl;
                            expScreenT = st;
                            expScreenR = sr;
                            expScreenB = sb;
                            expSongIdx = songIdx;
                            expCols = slots[si].cols;
                            expRows = slots[si].rows;
                            continue;
                        }

                        drawGalleryPoster(
                                canvas,
                                sl, st, sr, sb,
                                songIdx, slots[si].cols, slots[si].rows,
                                songs.get(songIdx),
                                songIdx == playingIdx,
                                false,
                                isPlaying,
                                nowMs
                        );
                        rendered++;
                    }
                }
            }

            // 置顶绘制展开的 6x6 主角画框，保证过渡期间阴影与光环永不被相邻块遮盖
            if (hasDeferredExpanded && expSongIdx >= 0 && expSongIdx < songs.size()) {
                drawGalleryPoster(
                        canvas,
                        expScreenL, expScreenT, expScreenR, expScreenB,
                        expSongIdx, expCols, expRows,
                        songs.get(expSongIdx),
                        expSongIdx == playingIdx,
                        true,
                        isPlaying,
                        nowMs
                );
            }
            canvas.restore();
        }

        private void drawGalleryPoster(
                Canvas canvas,
                float l,
                float t,
                float r,
                float b,
                int songIndex,
                int colSpan,
                int rowSpan,
                MusicModels.SongItem song,
                boolean isCurrent,
                boolean isExpanded,
                boolean isActivelyPlaying,
                long nowMs) {
            float w = r - l;
            float h = b - t;
            if (w <= 2f || h <= 2f) {
                return;
            }

            // 开场对角波浪入场（基于屏幕位置自适应，支持任意象限）
            float waveAlpha = 1f;
            float waveLiftY = 0f;
            float waveScale = 1f;
            if (waveStartMs > 0L) {
                long delayMs = Math.max(0L, Math.min(340L, Math.round((l / 52f) * 14f + (t / 46f) * 14f)));
                long elapsed = nowMs - waveStartMs - delayMs;
                if (elapsed <= 0L) {
                    return;
                }
                if (elapsed < 340L) {
                    float wp = RecordWallLayout.easeOutFolia(elapsed / 340f);
                    waveAlpha = wp;
                    waveLiftY = (1f - wp) * -18f;
                    waveScale = 0.93f + 0.07f * wp;
                }
            }

            canvas.save();
            if (waveLiftY != 0f || waveScale != 1f) {
                canvas.translate(0f, waveLiftY);
                canvas.scale(waveScale, waveScale, (l + r) * 0.5f, (t + b) * 0.5f);
            }

            float radius = isExpanded ? 8f : Math.max(3f, Math.min(7f, 5.5f * camScale));
            posterBoundsRect.set(l, t, r, b);

            if (isExpanded) {
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(null);
                paint.setColor(0x66000000);
                arcRect.set(l - 3f, t + 4f, r + 3f, b + 8f);
                canvas.drawRoundRect(arcRect, radius + 3f, radius + 3f, paint);
            }

            clipPath.reset();
            clipPath.addRoundRect(posterBoundsRect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);

            // 1. 莫兰迪底色
            int phColor = PLACEHOLDER_PALETTE[Math.abs(song.mid.hashCode()) % PLACEHOLDER_PALETTE.length];
            paint.setAlpha(Math.round(255f * waveAlpha));
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(phColor);
            canvas.drawRect(posterBoundsRect, paint);

            // 2. 封面绘制：展开卡采用 288px Hero 图，其余小卡采用 128px 轻存图
            Bitmap bmp = null;
            long loadedAt = nowMs;
            int cardAccent = smoothPriColor;
            if (isExpanded) {
                CoverCache.CoverEntry he = coverCache.getOrRequestHero(
                        song.cacheKey(), song.albumMid, song.coverUrl, coverReadyInvalidator);
                if (he != null && he.bitmap != null && !he.bitmap.isRecycled()) {
                    bmp = he.bitmap;
                    loadedAt = he.loadedAtMs;
                    cardAccent = he.primaryArgb;
                }
            }
            if (bmp == null) {
                CoverCache.CoverEntry we = coverCache.getOrRequestWall(
                        song.cacheKey(), song.coverUrl, coverReadyInvalidator);
                if (we != null && we.bitmap != null && !we.bitmap.isRecycled()) {
                    bmp = we.bitmap;
                    loadedAt = we.loadedAtMs;
                    cardAccent = we.primaryArgb;
                }
            }

            if (bmp != null) {
                float fade = Math.min(1f, Math.max(0.2f, (nowMs - loadedAt) / 220f)) * waveAlpha;
                paint.setAlpha(Math.round(255f * fade));
                drawCenterCropBitmap(canvas, bmp, posterBoundsRect);
                paint.setAlpha(255);
            }

            // 3. Folia Poster Tint（柔和主题暗纱）
            if (!isExpanded && !isCurrent) {
                int tintColor = Color.argb(
                        Math.round(44f * waveAlpha),
                        Color.red(smoothPriColor) / 3,
                        Color.green(smoothPriColor) / 3,
                        Color.blue(smoothSecColor) / 2
                );
                paint.setColor(tintColor);
                canvas.drawRect(posterBoundsRect, paint);
            }

            // 4. 分支渲染：展开主角画框 vs LOD 自适应小海报
            if (isExpanded && w >= 165f && h >= 165f) {
                drawExpandedPosterInterior(canvas, l, t, r, b, song, isCurrent, isActivelyPlaying, cardAccent, nowMs);
            } else {
                boolean isHeroTile = colSpan >= 3 && rowSpan >= 3;
                drawCompactPosterInterior(canvas, songIndex, isHeroTile, l, t, r, b, song, isCurrent, isActivelyPlaying, cardAccent, nowMs);
            }

            // 5. 熄灯聚光（Lights-Out）
            if (!isExpanded && !isCurrent && lightsOutAnim > 0.01f) {
                paint.setShader(null);
                paint.setColor(Color.argb(Math.round(210f * lightsOutAnim), 3, 4, 9));
                canvas.drawRect(posterBoundsRect, paint);
            }

            canvas.restore(); // clipPath

            // 6. Folia 内敛光边
            if (isCurrent || isExpanded) {
                borderPaint.setStrokeWidth(isExpanded ? 2.0f : 1.7f);
                borderPaint.setColor(Color.argb(isExpanded ? 220 : 240,
                        Color.red(cardAccent), Color.green(cardAccent), Color.blue(cardAccent)));
                canvas.drawRoundRect(posterBoundsRect, radius, radius, borderPaint);
            } else {
                borderPaint.setStrokeWidth(0.75f);
                borderPaint.setColor(0x16FFFFFF);
                canvas.drawRoundRect(posterBoundsRect, radius, radius, borderPaint);
            }

            canvas.restore(); // wave transform
        }

        private void drawCompactPosterInterior(
                Canvas canvas,
                int songIndex,
                boolean isHeroTile,
                float l,
                float t,
                float r,
                float b,
                MusicModels.SongItem song,
                boolean isCurrent,
                boolean isActivelyPlaying,
                int cardAccent,
                long nowMs) {
            float w = r - l;
            float h = b - t;

            // LOD 优雅降级：缩小至全景视图时，过小卡片隐藏文字与暗幕，纯粹展现封面海拼贴
            boolean showTitle = w >= 66f && h >= 52f;
            boolean showArtist = !song.artist.isEmpty() && w >= 90f && h >= 82f;

            if (showTitle) {
                float shadeH = Math.min(h * 0.62f, isHeroTile ? 64f : 44f);
                shaderMatrix.reset();
                shaderMatrix.setScale(1f, shadeH / 100f);
                shaderMatrix.postTranslate(l, b - shadeH);
                posterBottomShade.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(posterBottomShade);
                canvas.drawRect(l, b - shadeH, r, b, paint);
                paint.setShader(null);

                float pad = isHeroTile ? 9f : 6f;
                float maxTw = Math.max(14f, w - pad * 2f);
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(isHeroTile ? Math.min(15f, 12.5f * Math.max(0.9f, camScale)) : 10.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xF2F7F4EE);
                float titleY = b - (showArtist ? (isHeroTile ? 21f : 16f) : (isHeroTile ? 10f : 7f));
                canvas.drawText(TextUtils.ellipsize(song.name, textPaint, maxTw, TextUtils.TruncateAt.END).toString(),
                        l + pad, titleY, textPaint);

                if (showArtist) {
                    textPaint.setTypeface(tfRegular);
                    textPaint.setTextSize(isHeroTile ? 10f : 8.5f);
                    textPaint.setColor(0x99E5E7EB);
                    canvas.drawText(TextUtils.ellipsize(song.artist, textPaint, maxTw, TextUtils.TruncateAt.END).toString(),
                            l + pad, b - (isHeroTile ? 7.5f : 5f), textPaint);
                }
            }

            if (isCurrent && w >= 42f && h >= 42f) {
                paint.setColor(0xC8080A10);
                arcRect.set(l + 5f, t + 5f, l + (isActivelyPlaying ? 30f : 26f), t + 21f);
                canvas.drawRoundRect(arcRect, 4f, 4f, paint);
                if (isActivelyPlaying) {
                    paint.setColor(cardAccent);
                    float phase = nowMs / 170f;
                    for (int bi = 0; bi < 3; bi++) {
                        float bh = 3.5f + 6.5f * (0.5f + 0.5f * (float) Math.sin(phase + bi * 1.35f));
                        float bx = l + 10f + bi * 5f;
                        arcRect.set(bx, t + 17.5f - bh, bx + 2.8f, t + 17.5f);
                        canvas.drawRoundRect(arcRect, 1.4f, 1.4f, paint);
                    }
                } else {
                    textPaint.setTypeface(tfMono);
                    textPaint.setTextSize(9f);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(cardAccent);
                    canvas.drawText(String.format(Locale.US, "%02d", songIndex + 1), l + 15.5f, t + 16f, textPaint);
                }
            }
        }

        /**
         * Folia 招牌 6x6 展开主角画框内部：双向丝绒暗幕 + 悬浮流光歌词 + 底部直嵌无框播控（Borderless Chrome）。
         */
        private void drawExpandedPosterInterior(
                Canvas canvas,
                float l,
                float t,
                float r,
                float b,
                MusicModels.SongItem song,
                boolean isCurrent,
                boolean isActivelyPlaying,
                int cardAccent,
                long nowMs) {
            float w = r - l;
            float h = b - t;

            // 1. 双向丝绒暗幕（参照 wall.css L261 .lattice-poster.is-expanded .lattice-poster-shade）
            shaderMatrix.reset();
            shaderMatrix.setScale(w / 100f, 1f);
            shaderMatrix.postTranslate(l, t);
            expandedSideShade.setLocalMatrix(shaderMatrix);
            paint.setAlpha(255);
            paint.setShader(expandedSideShade);
            canvas.drawRect(l, t, r, b, paint);

            float bShadeH = h * 0.68f;
            shaderMatrix.reset();
            shaderMatrix.setScale(1f, bShadeH / 100f);
            shaderMatrix.postTranslate(l, b - bShadeH);
            expandedBottomShade.setLocalMatrix(shaderMatrix);
            paint.setAlpha(255);
            paint.setShader(expandedBottomShade);
            canvas.drawRect(l, b - bShadeH, r, b, paint);
            paint.setShader(null);

            // 展开控件延迟上浮淡入（参照 WALL_REFLOW_CONTROLS_REVEAL）
            float revealRaw = (nowMs - expandRevealStartMs - 110L) / 260f;
            float reveal = RecordWallLayout.easeOutFolia(revealRaw);
            float riseY = (1f - reveal) * 10f;
            int chromeAlpha = Math.round(255f * reveal);

            // 2. 左上 NOW 徽章 + 右上 ↗ 进入沉浸舞台无框圆钮
            paint.setColor(0xB8080A10);
            arcRect.set(l + 12f, t + 12f, l + 72f, t + 30f);
            canvas.drawRoundRect(arcRect, 4f, 4f, paint);
            textPaint.setTypeface(tfMono);
            textPaint.setTextSize(9.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(isCurrent ? cardAccent : 0xFFE5E7EB);
            String badgeTxt = (isCurrent ? "NOW·" : "NO·") + String.format(Locale.US, "%02d", expandedSongIndex + 1);
            canvas.drawText(badgeTxt, arcRect.centerX(), t + 24.5f, textPaint);

            expOpenStageHit.set(r - 44f, t + 8f, r - 8f, t + 44f);
            paint.setColor(Color.argb(Math.round(130f * reveal), 12, 16, 26));
            canvas.drawRoundRect(expOpenStageHit, 12f, 12f, paint);
            drawExpandArrowIcon(canvas, expOpenStageHit.centerX(), expOpenStageHit.centerY(),
                    Color.argb(chromeAlpha, 245, 247, 250));

            // 3. 海报中部：若有实时同步歌词则呈现「海报内悬浮流光歌词（Lattice Lyrics）」，否则呈现大号杂志级歌名排版
            float copyLeft = l + 14f;
            float maxCopyW = Math.max(40f, w - 28f);
            List<MusicModels.LyricLine> lyrics = isCurrent ? localAudio.getCurrentLyrics() : Collections.<MusicModels.LyricLine>emptyList();
            int posMs = isCurrent ? localAudio.getCurrentPositionMs() : 0;
            int durMs = isCurrent ? Math.max(1000, localAudio.getDurationMs()) : Math.max(1000, song.durationSec * 1000);
            int lrcIdx = (isCurrent && lyrics != null && !lyrics.isEmpty())
                    ? MusicModels.findActiveLyricIndex(lyrics, posMs) : -1;

            if (lrcIdx >= 0 && lrcIdx < lyrics.size()) {
                // 顶部小字曲名与歌手副标
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(11.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(Color.argb(Math.round(185f * reveal), 209, 213, 219));
                String miniMeta = song.artist.isEmpty() ? song.name : (song.name + " · " + song.artist);
                canvas.drawText(TextUtils.ellipsize(miniMeta, textPaint, maxCopyW, TextUtils.TruncateAt.END).toString(),
                        copyLeft, b - 122f + riseY, textPaint);

                // 当前行横向流光扫过歌词（Monet Sweep）
                String curLine = lyrics.get(lrcIdx).text;
                float sweepP = MusicModels.computeLineSweepProgress(lyrics, lrcIdx, posMs, durMs);
                drawSweptLyricLine(canvas, curLine, copyLeft, b - 102f + riseY, maxCopyW, 25f, sweepP, chromeAlpha, false);

                // 下一句待唱微透预览
                if (lrcIdx + 1 < lyrics.size()) {
                    textPaint.setShader(null);
                    textPaint.setTypeface(tfMedium);
                    textPaint.setTextSize(17.5f);
                    textPaint.setColor(Color.argb(Math.round(135f * reveal), 216, 222, 233));
                    canvas.drawText(TextUtils.ellipsize(lyrics.get(lrcIdx + 1).text, textPaint, maxCopyW, TextUtils.TruncateAt.END).toString(),
                            copyLeft, b - 66f + riseY, textPaint);
                }
            } else {
                // 杂志封面大标题排版
                textPaint.setShader(null);
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(20.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFF7F4EE);
                canvas.drawText(TextUtils.ellipsize(song.name, textPaint, maxCopyW, TextUtils.TruncateAt.END).toString(),
                        copyLeft, b - 88f + riseY * 0.5f, textPaint);

                textPaint.setTypeface(tfRegular);
                textPaint.setTextSize(12.5f);
                textPaint.setColor(0xCCE2E8F0);
                String sub = song.artist.isEmpty() ? song.album : song.artist;
                canvas.drawText(TextUtils.ellipsize(sub, textPaint, maxCopyW, TextUtils.TruncateAt.END).toString(),
                        copyLeft, b - 66f + riseY * 0.5f, textPaint);
            }

            if (reveal <= 0.04f) {
                return;
            }

            // 4. 海报底部直嵌无框播控（参照 LatticeChrome.css：无背景卡片，纯矢量悬浮于暗幕之上 + 2px 进度线）
            float btnTop = b - 54f + riseY;
            float btnBot = b - 18f + riseY;
            expPlayBtnHit.set(l + 10f, btnTop, l + 48f, btnBot);
            expPrevBtnHit.set(l + 50f, btnTop, l + 86f, btnBot);
            expNextBtnHit.set(l + 88f, btnTop, l + 124f, btnBot);
            expVolDownHit.set(l + 128f, btnTop, l + 162f, btnBot);
            expVolUpHit.set(l + 164f, btnTop, l + 198f, btnBot);
            expSeekHit.set(l + 12f, b - 18f, r - 12f, b);

            boolean showPause = isCurrent && isActivelyPlaying;
            drawGhostChromeButton(canvas, expPlayBtnHit, showPause ? "pause" : "play", true, chromeAlpha, nowMs);
            drawGhostChromeButton(canvas, expPrevBtnHit, "prev", false, chromeAlpha, nowMs);
            drawGhostChromeButton(canvas, expNextBtnHit, "next", false, chromeAlpha, nowMs);
            drawGhostChromeButton(canvas, expVolDownHit, "vol_down", false, chromeAlpha, nowMs);
            drawGhostChromeButton(canvas, expVolUpHit, "vol_up", false, chromeAlpha, nowMs);

            // 右侧等宽时间读数
            textPaint.setShader(null);
            textPaint.setTypeface(tfMono);
            textPaint.setTextSize(10.5f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(Color.argb(Math.round(180f * reveal), 240, 244, 248));
            String timeStr = isCurrent
                    ? (formatMmSs(posMs / 1000f) + "/" + formatMmSs(durMs / 1000f))
                    : formatMmSs(song.durationSec);
            canvas.drawText(timeStr, r - 12f, (btnTop + btnBot) * 0.5f + 4f, textPaint);

            // 底缘 2px 纯粹极细进度线
            float lineY = b - 10f + riseY;
            paint.setShader(null);
            paint.setColor(Color.argb(Math.round(64f * reveal), 255, 255, 255));
            canvas.drawRect(l + 14f, lineY, r - 14f, lineY + 2f, paint);
            if (isCurrent && durMs > 0) {
                float ratio = Math.max(0f, Math.min(1f, posMs / (float) durMs));
                if (ratio > 0f) {
                    paint.setColor(Color.argb(chromeAlpha, 255, 255, 255));
                    canvas.drawRect(l + 14f, lineY, l + 14f + (w - 28f) * ratio, lineY + 2.2f, paint);
                }
            }
        }

        private void drawGhostChromeButton(
                Canvas canvas,
                RectF r,
                String iconKey,
                boolean primary,
                int alpha,
                long nowMs) {
            String actKey = ("play".equals(iconKey) || "pause".equals(iconKey)) ? "toggle" : iconKey;
            boolean flashing = actKey.equals(pressedAction) && nowMs < pressedUntilMs;
            if (flashing || primary) {
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(null);
                paint.setColor(Color.argb(Math.round((flashing ? 72f : 38f) * (alpha / 255f)), 255, 255, 255));
                canvas.drawRoundRect(r, 9f, 9f, paint);
            }
            int fg = Color.argb(primary ? alpha : Math.round(alpha * 0.78f), 247, 244, 238);
            canvas.save();
            float s = primary ? 0.70f : 0.62f;
            canvas.scale(s, s, r.centerX(), r.centerY());
            drawControlVector(canvas, iconKey, r.centerX(), r.centerY(), fg);
            canvas.restore();
        }

        private void drawExpandArrowIcon(Canvas canvas, float cx, float cy, int color) {
            borderPaint.setColor(color);
            borderPaint.setStrokeWidth(1.8f);
            borderPaint.setStrokeCap(Paint.Cap.ROUND);
            borderPaint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawLine(cx - 5f, cy + 5f, cx + 5f, cy - 5f, borderPaint);
            canvas.drawLine(cx - 1f, cy - 5f, cx + 5f, cy - 5f, borderPaint);
            canvas.drawLine(cx + 5f, cy - 5f, cx + 5f, cy + 1f, borderPaint);
            borderPaint.setStrokeCap(Paint.Cap.BUTT);
        }

        /**
         * 使用 LinearGradient + Matrix 绘制 Folia Monet Sweep 从左向右流光扫过的高亮歌词行（零分配）。
         *
         * @param allowWrap 允许把放不下的长句折成第二行，避免为了塞进一行把字号压到跟普通行一样大
         */
        private void drawSweptLyricLine(
                Canvas canvas,
                String rawLine,
                float x,
                float baselineY,
                float maxW,
                float textSizePx,
                float sweepProgress,
                int alpha,
                boolean allowWrap) {
            textPaint.setTypeface(tfMedium);
            // 用「假粗体」加粗而不再切 tfBold：字形步进不变，放大/缩小时字距不会跳
            textPaint.setFakeBoldText(true);
            textPaint.setTextAlign(Paint.Align.LEFT);
            // 字号下限只到 85%：长句宁可折行，也不能缩得比旁边普通行还小，保证"当前句永远最大"
            float minSize = textSizePx * 0.85f;
            float fitSize = textSizePx;
            textPaint.setTextSize(fitSize);
            while (fitSize > minSize && textPaint.measureText(rawLine) > maxW) {
                fitSize -= 1f;
                textPaint.setTextSize(fitSize);
            }

            String line1 = rawLine;
            String line2 = null;
            if (textPaint.measureText(rawLine) > maxW) {
                if (allowWrap) {
                    // 保持放大字号折成两行；第二行实在放不下才省略，绝不把整句缩成小字
                    String[] wrapped = wrapTwoLines(rawLine, textPaint, maxW);
                    if (wrapped != null) {
                        line1 = wrapped[0];
                        line2 = wrapped[1];
                    }
                }
                if (line2 == null) {
                    line1 = TextUtils.ellipsize(line1, textPaint, maxW, TextUtils.TruncateAt.END).toString();
                }
            }
            float lineW = Math.max(24f, textPaint.measureText(line1));

            // 逐字高亮：折成两行时先把第一行唱完，再轮到第二行，而不是两行同时从左扫到右
            int n1 = Math.max(1, line1.length());
            int n2 = (line2 == null) ? 0 : Math.max(1, line2.length());
            float total = n1 + n2;
            float swept = Math.max(0f, Math.min(1f, sweepProgress)) * total;
            float p1 = Math.min(1f, swept / n1);
            drawSweepSegment(canvas, line1, x, baselineY, lineW, p1, alpha);
            if (line2 != null && line2.length() > 0) {
                String tail = TextUtils.ellipsize(line2, textPaint, maxW, TextUtils.TruncateAt.END).toString();
                float p2 = Math.max(0f, Math.min(1f, (swept - n1) / n2));
                // 第二行尚未轮到前整体压暗，唱到了才跟着亮起来
                int alpha2 = (int) (alpha * (0.66f + 0.34f * p2));
                float tailW = Math.max(24f, textPaint.measureText(tail));
                drawSweepSegment(canvas, tail, x, baselineY + fitSize * 1.24f, tailW, p2, alpha2);
            }
            textPaint.setShader(null);
            textPaint.setAlpha(255);
            textPaint.setFakeBoldText(false);
        }

        /**
         * 当前句：先按普通行的颜色和透明度打底，再用「只覆盖已唱段」的白色擦除层盖上去。
         * 好处是进入/退出高亮时底色完全一致（不会突然变暗），扫光前沿也只是不透明度渐变，
         * 整句任何时刻的字形步进都和相邻行一模一样。
         */
        private void drawSweepLocal(Canvas canvas, String text, float y, float lineW, float progress, int alpha, int color) {
            textPaint.setShader(null);
            textPaint.setColor(0x00000000);
            textPaint.setAlpha(Math.round(alpha * 0.52f));
            canvas.drawText(text, 0f, y + 1.2f, textPaint);
            textPaint.setColor(color);
            textPaint.setAlpha(Math.round(alpha * 0.62f));
            canvas.drawText(text, 0f, y, textPaint);
            if (progress <= 0.002f) {
                return;
            }
            float bandW = Math.max(56f, lineW * 0.34f);
            float frontX = -bandW + (lineW + bandW * 1.3f) * progress;
            shaderMatrix.reset();
            shaderMatrix.setScale(bandW / 100f, 1f);
            shaderMatrix.postTranslate(frontX, 0f);
            lyricWipeGrad.setLocalMatrix(shaderMatrix);
            canvas.save();
            canvas.clipRect(-bandW, y - 120f, frontX + bandW, y + 120f);
            textPaint.setAlpha(255);
            textPaint.setShader(lyricWipeGrad);
            canvas.drawText(text, 0f, y, textPaint);
            canvas.restore();
        }

        /** 单句歌词的固定排版结果：字号、折行、行长都只算一次。 */
        private final class LyricLayout {
            float maxW;
            float size;
            String line1;
            String line2;
            float w1;
            float w2;
        }

        private final HashMap<String, LyricLayout> lyricLayoutCache = new HashMap<>();

        /**
         * 只要求一次排版：字号从 31 往下试到 26.5，还放不下就折两行（第二行超宽才省略）。
         * 动画阶段一律复用这份结果，靠 canvas 等比缩放表现「当前句放大」，
         * 因此字距完全由固定字形步进乘一个连续标量得到，绝不会一跳一跳。
         */
        private LyricLayout lyricLayoutFor(String text, float maxW) {
            LyricLayout cached = lyricLayoutCache.get(text);
            if (cached != null && Math.abs(cached.maxW - maxW) < 0.5f) {
                return cached;
            }
            LyricLayout lay = new LyricLayout();
            lay.maxW = maxW;
            textPaint.setShader(null);
            textPaint.setTypeface(tfMedium);
            textPaint.setFakeBoldText(false);
            textPaint.setTextAlign(Paint.Align.LEFT);
            float size = 31f;
            textPaint.setTextSize(size);
            while (size > 26.5f && textPaint.measureText(text) > maxW) {
                size -= 0.5f;
                textPaint.setTextSize(size);
            }
            lay.size = size;
            lay.line1 = text;
            lay.line2 = null;
            if (textPaint.measureText(text) > maxW) {
                String[] wrapped = wrapTwoLines(text, textPaint, maxW);
                if (wrapped != null) {
                    lay.line1 = wrapped[0];
                    lay.line2 = wrapped[1];
                } else {
                    lay.line1 = TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END).toString();
                }
            }
            if (lay.line2 != null && textPaint.measureText(lay.line2) > maxW) {
                lay.line2 = TextUtils.ellipsize(lay.line2, textPaint, maxW, TextUtils.TruncateAt.END).toString();
            }
            lay.w1 = Math.max(24f, textPaint.measureText(lay.line1));
            lay.w2 = lay.line2 == null ? 0f : Math.max(24f, textPaint.measureText(lay.line2));
            if (lyricLayoutCache.size() > 400) {
                lyricLayoutCache.clear();
            }
            lyricLayoutCache.put(text, lay);
            return lay;
        }

        /** 单行扫光：progress 0→1 表示这行从左到右被"唱"完。 */
        private void drawSweepSegment(Canvas canvas, String text, float x, float y, float lineW, float progress, int alpha) {
            float bandW = Math.max(36f, lineW * 0.28f);
            float frontX = x - bandW + (lineW + bandW * 1.3f) * progress;
            shaderMatrix.reset();
            shaderMatrix.setScale(bandW / 100f, 1f);
            shaderMatrix.postTranslate(frontX, 0f);
            lyricSweepGrad.setLocalMatrix(shaderMatrix);
            textPaint.setAlpha(alpha);
            textPaint.setShader(lyricSweepGrad);
            canvas.drawText(text, x, y, textPaint);
        }

        /** 二分找到在 maxW 内能放下的最长字符数。 */
        private int fitPrefixLength(String text, Paint p, float maxW) {
            int lo = 0;
            int hi = text.length();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (p.measureText(text, 0, mid) <= maxW) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return lo;
        }

        /** 把一句拆成两行；拆不动就返回 null（调用方退回单行省略）。 */
        private String[] wrapTwoLines(String text, Paint p, float maxW) {
            int cut = fitPrefixLength(text, p, maxW);
            int sp = text.lastIndexOf(' ', cut);
            if (sp > cut * 0.6f) {
                cut = sp;
            }
            if (cut <= 0 || cut >= text.length()) {
                return null;
            }
            String head = text.substring(0, cut).trim();
            String tail = text.substring(cut).trim();
            if (head.isEmpty() || tail.isEmpty()) {
                return null;
            }
            return new String[]{head, tail};
        }

        // ==================== 视图 2：「沉浸」舞台（探出式黑胶封套 + 5 行流光弹簧歌词） ====================

        private void drawStageView(Canvas canvas, long nowMs) {
            for (int i = 0; i < stageLyricRowHits.length; i++) {
                stageLyricRowHits[i].setEmpty();
                stageLyricRowIndices[i] = -1;
            }

            if (playMode == MODE_PC) {
                drawPcStageContent(canvas, nowMs);
            } else {
                drawLocalStageContent(canvas, nowMs);
            }
        }

        private void drawLocalStageContent(Canvas canvas, long nowMs) {
            MusicModels.SongItem song = localAudio.getCurrentSong();
            boolean playing = localAudio.getState() == LocalAudioController.PlayState.PLAYING;
            int posMs = localAudio.getCurrentPositionMs();
            int durMs = localAudio.getDurationMs();

            Bitmap heroBmp = null;
            if (song != null) {
                CoverCache.CoverEntry he = coverCache.getOrRequestHero(
                        song.cacheKey(), song.albumMid, song.coverUrl, coverReadyInvalidator);
                if (he != null && he.bitmap != null && !he.bitmap.isRecycled()) {
                    heroBmp = he.bitmap;
                } else {
                    CoverCache.CoverEntry we = coverCache.getOrRequestWall(
                            song.cacheKey(), song.coverUrl, coverReadyInvalidator);
                    if (we != null && we.bitmap != null && !we.bitmap.isRecycled()) {
                        heroBmp = we.bitmap;
                    }
                }
            }
            if (heroBmp != cachedHeroBitmapRef) {
                cachedHeroBitmapRef = heroBmp;
                cachedHeroShader = (heroBmp != null && !heroBmp.isRecycled())
                        ? new BitmapShader(heroBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        : null;
            }

            // 1. 左侧：探出式旋转黑胶艺术封套（Sleeve + Peek Vinyl）
            drawSleeveAndPeekVinyl(canvas, heroBmp, cachedHeroShader, smoothPriColor);

            // 2. 封套下方：曲名、歌手、流光细进度条、无框微玻态五键
            float leftX = 38f;
            float rightX = 304f;
            float metaMaxW = rightX - leftX;
            if (song == null) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(20f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFF9EA6B8);
                canvas.drawText("未选择唱片", leftX, 286f, textPaint);
            } else {
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(19.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFF7F4EE);
                canvas.drawText(TextUtils.ellipsize(song.name, textPaint, metaMaxW, TextUtils.TruncateAt.END).toString(),
                        leftX, 282f, textPaint);

                textPaint.setTypeface(tfRegular);
                textPaint.setTextSize(13f);
                textPaint.setColor(0xAA9EA6B8);
                String sub = song.artist.isEmpty() ? song.album : song.artist;
                if (!localAudio.getQualityLabel().isEmpty()) {
                    sub += " · " + localAudio.getQualityLabel();
                }
                canvas.drawText(TextUtils.ellipsize(sub, textPaint, metaMaxW, TextUtils.TruncateAt.END).toString(),
                        leftX, 305f, textPaint);
            }

            drawSleekSeekBar(canvas, stageSeekHit.left, stageSeekHit.right, 336f, posMs / 1000f, durMs / 1000f, smoothPriColor);
            drawStageTransportRow(canvas, playing, nowMs);

            // 3. 右侧：5 行流体弹簧阻尼滚动 + 横向流光扫过歌词（无歌词则展示 Lumiere 丝绸弦波）
            List<MusicModels.LyricLine> lyrics = localAudio.getCurrentLyrics();
            if (lyrics != null && !lyrics.isEmpty()) {
                drawFluidStageLyrics(canvas, lyrics, posMs, durMs);
            } else {
                drawSilkWaveStage(canvas, song != null ? song.album : "", playing, smoothPriColor, smoothSecColor, nowMs);
            }
        }

        private void drawPcStageContent(Canvas canvas, long nowMs) {
            MusicState.Snapshot snap = MusicState.getInstance().getLatest();
            boolean stale = MusicState.getInstance().isStale(nowMs);
            int accent = snap == null ? 0xFF38BDF8 : snap.accentColorArgb;
            boolean playing = snap != null && "Playing".equals(snap.status) && !stale;

            drawSleeveAndPeekVinyl(canvas, pcCoverBitmap, pcCoverShader, accent);

            float leftX = 38f;
            float rightX = 304f;
            float metaMaxW = rightX - leftX;
            boolean idle = snap == null || "Idle".equals(snap.status) || snap.title.isEmpty();

            if (idle) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(19.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFF8E95A5);
                canvas.drawText(stale ? "电脑副屏等待连接" : "电脑未在播放", leftX, 286f, textPaint);
                drawSleekSeekBar(canvas, stageSeekHit.left, stageSeekHit.right, 336f, 0f, 0f, accent);
            } else {
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(19.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFF7F4EE);
                canvas.drawText(TextUtils.ellipsize(snap.title, textPaint, metaMaxW, TextUtils.TruncateAt.END).toString(),
                        leftX, 282f, textPaint);

                textPaint.setTypeface(tfRegular);
                textPaint.setTextSize(13f);
                textPaint.setColor(0xAA9EA6B8);
                String sub = snap.artist.isEmpty() ? snap.appName : snap.artist;
                canvas.drawText(TextUtils.ellipsize(sub, textPaint, metaMaxW, TextUtils.TruncateAt.END).toString(),
                        leftX, 305f, textPaint);

                float curPos = MusicState.getInstance().computeDisplayPositionSec(nowMs);
                drawSleekSeekBar(canvas, stageSeekHit.left, stageSeekHit.right, 336f, curPos, snap.durationSec, accent);
            }
            drawStageTransportRow(canvas, playing, nowMs);
            List<MusicModels.LyricLine> pcLyrics = snap == null ? null : snap.lyrics;
            if (pcLyrics != null && !pcLyrics.isEmpty() && !idle) {
                int pcPosMs = (int) (MusicState.getInstance().computeDisplayPositionSec(nowMs) * 1000f);
                int pcDurMs = (int) (Math.max(1f, snap.durationSec) * 1000f);
                drawFluidStageLyrics(canvas, pcLyrics, pcPosMs, pcDurMs);
            } else {
                drawSilkWaveStage(canvas, snap != null ? snap.album : "", playing, accent, 0xFF6366F1, nowMs);
            }
        }

        /**
         * 立体艺术唱片封套 + 右侧滑出式旋转黑胶唱盘（播放时滑出旋转，暂停微收）。
         */
        private void drawSleeveAndPeekVinyl(Canvas canvas, Bitmap coverBmp, BitmapShader coverShader, int accent) {
            float cy = sleeveRect.centerY();
            float discR = 83f;
            float discCx = sleeveRect.right - 22f + 58f * vinylPeekProgress;

            // 1. 先绘制从封套右侧探出的旋转纹理黑胶唱盘
            canvas.save();
            canvas.translate(discCx, cy);
            canvas.rotate(discAngleDeg);

            paint.setAlpha(255);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(0xFF0E1117);
            canvas.drawCircle(0f, 0f, discR, paint);

            paint.setAlpha(255);
            paint.setShader(unitDiscSheen);
            canvas.drawCircle(0f, 0f, discR, paint);
            paint.setShader(null);

            borderPaint.setStrokeWidth(0.9f);
            borderPaint.setColor(0xFF222836);
            for (float rr = 34f; rr <= discR - 6f; rr += 9f) {
                canvas.drawCircle(0f, 0f, rr, borderPaint);
            }
            borderPaint.setStrokeWidth(1.2f);
            borderPaint.setColor(0x28FFFFFF);
            canvas.drawCircle(0f, 0f, discR, borderPaint);

            // 黑胶中心圆标
            float labelR = 28f;
            if (coverBmp != null && !coverBmp.isRecycled() && coverShader != null) {
                float s = (labelR * 2f) / Math.max(1, Math.min(coverBmp.getWidth(), coverBmp.getHeight()));
                shaderMatrix.reset();
                shaderMatrix.setScale(s, s);
                shaderMatrix.postTranslate(-coverBmp.getWidth() * s * 0.5f, -coverBmp.getHeight() * s * 0.5f);
                coverShader.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(coverShader);
                canvas.drawCircle(0f, 0f, labelR, paint);
                paint.setShader(null);
            } else {
                paint.setColor(accent);
                canvas.drawCircle(0f, 0f, labelR, paint);
            }
            paint.setColor(0xFF07090E);
            canvas.drawCircle(0f, 0f, 6.5f, paint);
            canvas.restore();

            // 2. 绘制封套右侧投在黑胶上的柔和立体阴影
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x66000000);
            tempRect.set(sleeveRect.left + 4f, sleeveRect.top + 6f, sleeveRect.right + 8f, sleeveRect.bottom + 8f);
            canvas.drawRoundRect(tempRect, 10f, 10f, paint);

            // 3. 绘制立体圆角专辑封套本体
            clipPath.reset();
            clipPath.addRoundRect(sleeveRect, 9f, 9f, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);
            paint.setAlpha(255);
            if (coverBmp != null && !coverBmp.isRecycled()) {
                drawCenterCropBitmap(canvas, coverBmp, sleeveRect);
            } else {
                paint.setColor(0xFF1A2232);
                canvas.drawRect(sleeveRect, paint);
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(34f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0x66FFFFFF);
                canvas.drawText("♪", sleeveRect.centerX(), sleeveRect.centerY() + 12f, textPaint);
            }
            // 实体黑胶纸封套左侧压痕高光（Spine Crease）
            paint.setColor(0x28FFFFFF);
            canvas.drawRect(sleeveRect.left + 8f, sleeveRect.top, sleeveRect.left + 9.2f, sleeveRect.bottom, paint);
            paint.setColor(0x38000000);
            canvas.drawRect(sleeveRect.left + 9.2f, sleeveRect.top, sleeveRect.left + 10.5f, sleeveRect.bottom, paint);
            canvas.restore();

            borderPaint.setStrokeWidth(1.1f);
            borderPaint.setColor(0x2EFFFFFF);
            canvas.drawRoundRect(sleeveRect, 9f, 9f, borderPaint);
        }

        /**
         * 连续滚动的歌词舞台：以 lyricAnchor（可为小数）为中心，按到中心的距离插值字号/透明度，
         * 切行时整排歌词平滑上滑或下滑（参考 Salt Player 的简化版），当前句保留流光高亮。
         */
        private void drawFluidStageLyrics(
                Canvas canvas,
                List<MusicModels.LyricLine> lyrics,
                int posMs,
                int durMs) {
            int active = MusicModels.findActiveLyricIndex(lyrics, posMs);
            if (active < 0) {
                active = 0;
            }
            float anchor = lyricAnchor >= 0f ? lyricAnchor : active;
            float baseCenterY = 238f;
            float rowStep = 68f;
            float xLeft = stageLyricsArea.left + 10f;
            float maxW = stageLyricsArea.width() - 18f;
            int baseIdx = (int) Math.floor(anchor) - 3;

            canvas.save();
            canvas.clipRect(stageLyricsArea);

            for (int slot = 0; slot < stageLyricRowHits.length; slot++) {
                int li = baseIdx + slot;
                if (li < 0 || li >= lyrics.size()) {
                    continue;
                }
                float rel = li - anchor;                 // -3..3 的连续偏移，滑动过程中为小数
                float dist = Math.abs(rel);
                if (dist > 3.1f) {
                    continue;
                }
                float rowY = baseCenterY + rel * rowStep;

                // 距离越远字越小越淡；当前句 31px，相邻 22.5px，再远 17px
                float sz = dist <= 1f
                        ? lerp(31f, 22.5f, dist)
                        : lerp(22.5f, 17f, Math.min(1f, dist - 1f));
                // 明暗阶梯：以当前句为基准做等比衰减 alpha = 255 × 0.42^距离，
                // 0 句 255（纯白）→ 1 句 102 → 2 句 41 → 3 句 16，
                // 从中心向上下两侧严格单调递减，过渡中的行按同一曲线连续插值，不会出现明暗反转。
                int alpha = Math.max(30, Math.round(255f * (float) Math.pow(0.55f, dist)));
                // 当前句用纯白拉满对比，邻句偏冷灰，配合透明度阶梯进一步拉开层级
                int textColor = dist < 0.5f ? 0xFFFFFFFF : Color.argb(alpha, 226, 232, 244);

                if (dist < 1.7f) {
                    stageLyricRowIndices[slot] = li;
                    stageLyricRowHits[slot].set(xLeft - 10f, rowY - 42f, stageLyricsArea.right, rowY + 30f);
                }

                String text = lyrics.get(li).text;
                boolean isActiveRow = li == active && dist < 0.5f;

                // 关键：每句歌词的排版（字号 / 折行 / 行长）只算一次并缓存，
                // 之后所有动画只做 canvas 等比缩放，绝不逐帧 measureText，
                // 这样字形步进（字距）在整个放大/缩小过程中严格线性，不会跳。
                LyricLayout lay = lyricLayoutFor(text, maxW);
                float scale = lay.size > 0f ? Math.min(1f, sz / lay.size) : 1f;
                float capBox = lay.size * 0.72f;   // 视觉盒高度，缩放时以它为中心，避免整句上下抽动

                if (isActiveRow) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setShader(null);
                    paint.setColor(smoothPriColor);
                    canvas.drawCircle(stageLyricsArea.left + 1f, rowY - 6.5f, 3.2f * (1f - dist * 1.4f), paint);
                }

                canvas.save();
                canvas.translate(xLeft, rowY - capBox * 0.5f);
                canvas.scale(scale, scale);
                textPaint.setTypeface(tfMedium);
                textPaint.setFakeBoldText(false);
                textPaint.setTextSize(lay.size);
                textPaint.setTextAlign(Paint.Align.LEFT);
                float baseY = capBox * 0.5f;

                if (isActiveRow) {
                    float sweep = MusicModels.computeLineSweepProgress(lyrics, active, posMs, durMs);
                    int n1 = Math.max(1, lay.line1.length());
                    int n2 = lay.line2 == null ? 0 : Math.max(1, lay.line2.length());
                    float swept = Math.max(0f, Math.min(1f, sweep)) * (n1 + n2);
                    drawSweepLocal(canvas, lay.line1, baseY, lay.w1, Math.min(1f, swept / n1), alpha, 0xFFFFFFFF);
                    if (lay.line2 != null) {
                        float p2 = Math.max(0f, Math.min(1f, (swept - n1) / n2));
                        int a2 = (int) (alpha * (0.78f + 0.22f * p2));
                        drawSweepLocal(canvas, lay.line2, baseY + lay.size * 1.24f, lay.w2, p2, a2, 0xFFFFFFFF);
                    }
                } else {
                    textPaint.setShader(null);
                    textPaint.setColor(0x00000000);
                    textPaint.setAlpha(Math.round(alpha * 0.52f));
                    canvas.drawText(lay.line1, 0f, baseY + 1.2f, textPaint);
                    if (lay.line2 != null) {
                        canvas.drawText(lay.line2, 0f, baseY + lay.size * 1.24f + 1.2f, textPaint);
                    }
                    textPaint.setColor(textColor);
                    canvas.drawText(lay.line1, 0f, baseY, textPaint);
                    if (lay.line2 != null) {
                        textPaint.setColor(Color.argb(Math.round(alpha * 0.62f), 226, 232, 244));
                        canvas.drawText(lay.line2, 0f, baseY + lay.size * 1.24f, textPaint);
                    }
                }
                canvas.restore();
                textPaint.setShader(null);
                textPaint.setAlpha(255);
            }
            canvas.restore();
        }

        /**
         * 无歌词时的 Folia Lumiere 丝绸交织声波弦线舞台（极简优雅，替代粗重柱状图）。
         */
        private void drawSilkWaveStage(
                Canvas canvas,
                String albumTitle,
                boolean playing,
                int priColor,
                int secColor,
                long nowMs) {
            float x0 = stageLyricsArea.left + 8f;
            float x1 = stageLyricsArea.right - 8f;
            float midY = 236f;
            float t = nowMs / 1000f;

            borderPaint.setStyle(Paint.Style.STROKE);
            for (int s = 0; s < 3; s++) {
                wavePath.reset();
                float amp = playing ? (22f - s * 5f) : (4f - s * 1f);
                float freq = 0.014f + s * 0.004f;
                float speed = (playing ? 2.4f : 0.4f) * (s % 2 == 0 ? 1f : -0.8f);
                int steps = 36;
                for (int i = 0; i <= steps; i++) {
                    float px = x0 + (x1 - x0) * (i / (float) steps);
                    float env = (float) Math.sin(Math.PI * (i / (float) steps));
                    float py = midY + env * amp * (float) Math.sin((px - x0) * freq + t * speed + s * 1.3f);
                    if (i == 0) {
                        wavePath.moveTo(px, py);
                    } else {
                        wavePath.lineTo(px, py);
                    }
                }
                int c = s == 0 ? priColor : (s == 1 ? secColor : 0xFFFFFFFF);
                borderPaint.setStrokeWidth(s == 0 ? 2.2f : 1.3f);
                borderPaint.setColor(Color.argb(s == 0 ? 185 : (s == 1 ? 120 : 60),
                        Color.red(c), Color.green(c), Color.blue(c)));
                canvas.drawPath(wavePath, borderPaint);
            }

            if (albumTitle != null && !albumTitle.isEmpty()) {
                textPaint.setShader(null);
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(14f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0x889EA6B8);
                canvas.drawText(TextUtils.ellipsize("ALBUM · " + albumTitle, textPaint, stageLyricsArea.width() - 24f, TextUtils.TruncateAt.END).toString(),
                        stageLyricsArea.centerX(), midY + 68f, textPaint);
            }
        }

        private void drawSleekSeekBar(
                Canvas canvas,
                float xLeft,
                float xRight,
                float y,
                float posSec,
                float durSec,
                int accent) {
            tempRect.set(xLeft, y, xRight, y + 3f);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(tempRect, 1.5f, 1.5f, paint);

            float ratio = (durSec > 0.5f) ? Math.max(0f, Math.min(1f, posSec / durSec)) : 0f;
            if (ratio > 0f) {
                float fillX = xLeft + (xRight - xLeft) * ratio;
                tempRect.set(xLeft, y, fillX, y + 3f);
                paint.setColor(accent);
                canvas.drawRoundRect(tempRect, 1.5f, 1.5f, paint);
                canvas.drawCircle(fillX, y + 1.5f, 4.5f, paint);
            }

            textPaint.setTypeface(tfMono);
            textPaint.setTextSize(10.5f);
            textPaint.setColor(0x999EA6B8);
            textPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(formatMmSs(posSec), xLeft, y + 19f, textPaint);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(formatMmSs(durSec), xRight, y + 19f, textPaint);
        }

        private void drawStageTransportRow(Canvas canvas, boolean isPlaying, long nowMs) {
            drawStageButton(canvas, stageVolDown, "vol_down", false, nowMs);
            drawStageButton(canvas, stagePrev, "prev", false, nowMs);
            drawStageButton(canvas, stageToggle, isPlaying ? "pause" : "play", true, nowMs);
            drawStageButton(canvas, stageNext, "next", false, nowMs);
            drawStageButton(canvas, stageVolUp, "vol_up", false, nowMs);
        }

        private void drawStageButton(Canvas canvas, RectF r, String iconKey, boolean primary, long nowMs) {
            String actKey = ("play".equals(iconKey) || "pause".equals(iconKey)) ? "toggle" : iconKey;
            boolean flashing = actKey.equals(pressedAction) && nowMs < pressedUntilMs;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            if (primary) {
                paint.setColor(flashing ? 0xFFD1D5DB : 0xFFF7F4EE);
                canvas.drawRoundRect(r, 29f, 29f, paint);
            } else {
                paint.setColor(flashing ? 0x30FFFFFF : 0x16FFFFFF);
                canvas.drawRoundRect(r, 15f, 15f, paint);
            }
            int fg = primary ? 0xFF0A0D14 : 0xFFE5E7EB;
            canvas.save();
            float s = primary ? 0.86f : 0.72f;
            canvas.scale(s, s, r.centerX(), r.centerY());
            drawControlVector(canvas, iconKey, r.centerX(), r.centerY(), fg);
            canvas.restore();
        }

        // ==================== 视图 3：无框画廊式歌单曲库 ====================

        private List<MusicModels.PlaylistItem> activePlaylistList() {
            return (playlistSourceTab == PL_SOURCE_USER && userProfile != null && userProfile.loggedIn)
                    ? userPlaylists : recommendPlaylists;
        }

        private float computePlaylistMaxScroll() {
            List<MusicModels.PlaylistItem> list = activePlaylistList();
            if (list.isEmpty()) {
                return 0f;
            }
            int cols = (list.size() + 1) / 2;
            float totalW = cols * 154f - 8f;
            return Math.max(0f, totalW - plGridViewport.width());
        }

        private int hitTestPlaylistGrid(List<MusicModels.PlaylistItem> list, float sx, float sy) {
            for (int i = 0; i < list.size(); i++) {
                int col = i / 2;
                int row = i % 2;
                float left = plGridViewport.left + col * 154f - playlistScrollX;
                float top = plGridViewport.top + row * 168f;
                if (sx >= left && sx <= left + 146f && sy >= top && sy <= top + 160f) {
                    return i;
                }
            }
            return -1;
        }

        private void drawPlaylistsGallery(Canvas canvas) {
            boolean logged = userProfile != null && userProfile.loggedIn;
            drawSourcePill(canvas, plTabRecommend, "精选画廊", playlistSourceTab == PL_SOURCE_RECOMMEND);
            drawSourcePill(canvas, plTabMine, logged ? "我的收藏" : "扫码同步歌单", playlistSourceTab == PL_SOURCE_USER);
            drawSourcePill(canvas, plActionRefresh, "↻ 刷新", false);

            List<MusicModels.PlaylistItem> list = activePlaylistList();
            if (list.isEmpty()) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(15.5f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF9EA6B8);
                canvas.drawText(libraryLoading ? "正在同步歌单..." : "暂无歌单，轻点右上刷新",
                        plGridViewport.centerX(), plGridViewport.centerY(), textPaint);
                return;
            }

            canvas.save();
            canvas.clipRect(plGridViewport);
            for (int i = 0; i < list.size(); i++) {
                int col = i / 2;
                int row = i % 2;
                float l = plGridViewport.left + col * 154f - playlistScrollX;
                float t = plGridViewport.top + row * 168f;
                float r = l + 146f;
                float b = t + 160f;
                if (r < plGridViewport.left - 20f || l > plGridViewport.right + 20f) {
                    continue;
                }
                MusicModels.PlaylistItem pl = list.get(i);
                boolean isSelected = currentPlaylist != null && pl.id.equals(currentPlaylist.id);

                // 满铺封面画廊卡片（去除笨重外框）
                tempRect.set(l, t, r, b);
                clipPath.reset();
                clipPath.addRoundRect(tempRect, 8f, 8f, Path.Direction.CW);
                canvas.save();
                canvas.clipPath(clipPath);

                int fallbackCol = "liked".equals(pl.sourceTag) ? 0xFF6B1D2F
                        : ("daily".equals(pl.sourceTag) ? 0xFF1E3A6E : PLACEHOLDER_PALETTE[i % PLACEHOLDER_PALETTE.length]);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(null);
                paint.setColor(fallbackCol);
                canvas.drawRect(tempRect, paint);

                if (!pl.coverUrl.isEmpty()) {
                    CoverCache.CoverEntry ce = coverCache.getOrRequestWall("pl:" + pl.id, pl.coverUrl, coverReadyInvalidator);
                    if (ce != null && ce.bitmap != null && !ce.bitmap.isRecycled()) {
                        drawCenterCropBitmap(canvas, ce.bitmap, tempRect);
                    }
                } else {
                    textPaint.setTypeface(tfLight);
                    textPaint.setTextSize(30f);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xBBFFFFFF);
                    String badge = "liked".equals(pl.sourceTag) ? "♥" : ("daily".equals(pl.sourceTag) ? "30" : "♫");
                    canvas.drawText(badge, tempRect.centerX(), tempRect.centerY() - 4f, textPaint);
                }

                // 底部丝绒暗幕承载标题与曲目数
                shaderMatrix.reset();
                shaderMatrix.setScale(1f, 76f / 100f);
                shaderMatrix.postTranslate(l, b - 76f);
                posterBottomShade.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(posterBottomShade);
                canvas.drawRect(l, b - 76f, r, b, paint);
                paint.setShader(null);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(12f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFF7F4EE);
                canvas.drawText(TextUtils.ellipsize(pl.name, textPaint, 128f, TextUtils.TruncateAt.END).toString(),
                        l + 9f, b - 23f, textPaint);

                textPaint.setTypeface(tfMono);
                textPaint.setTextSize(9.5f);
                textPaint.setColor(0xAA9EA6B8);
                String meta = pl.trackCount > 0 ? (pl.trackCount + " TRACKS") : (pl.subscribed ? "SAVED" : "MIX");
                canvas.drawText(meta, l + 9f, b - 8f, textPaint);

                canvas.restore();

                borderPaint.setStrokeWidth(isSelected ? 2f : 0.8f);
                borderPaint.setColor(isSelected ? smoothPriColor : 0x1EFFFFFF);
                canvas.drawRoundRect(tempRect, 8f, 8f, borderPaint);
            }
            canvas.restore();
        }

        private void drawSourcePill(Canvas canvas, RectF r, String text, boolean active) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(active ? 0x32FFFFFF : 0x66111622);
            canvas.drawRoundRect(r, 17f, 17f, paint);
            borderPaint.setStrokeWidth(0.9f);
            borderPaint.setColor(active ? 0x55FFFFFF : 0x1CFFFFFF);
            canvas.drawRoundRect(r, 17f, 17f, borderPaint);

            textPaint.setTypeface(active ? tfMedium : tfRegular);
            textPaint.setTextSize(12f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(active ? 0xFFFFFFFF : 0xFFB8C1D1);
            canvas.drawText(text, r.centerX(), r.centerY() + 4.2f, textPaint);
        }

        // ==================== 模态浮层：扫码 / 账号 / 毛玻璃快捷控制 ====================

        private void drawQrOverlay(Canvas canvas) {
            drawModalBackdropAndFrame(canvas);

            paint.setColor(0xFFFFFFFF);
            canvas.drawRoundRect(qrBoxRect, 14f, 14f, paint);
            Bitmap qb = qrBitmap;
            if (qb != null && !qb.isRecycled()) {
                srcRect.set(0, 0, qb.getWidth(), qb.getHeight());
                dstRect.set(qrBoxRect.left + 12f, qrBoxRect.top + 12f, qrBoxRect.right - 12f, qrBoxRect.bottom - 12f);
                paint.setFilterBitmap(false);
                canvas.drawBitmap(qb, srcRect, dstRect, paint);
                paint.setFilterBitmap(true);
            } else {
                textPaint.setTypeface(tfRegular);
                textPaint.setTextSize(13.5f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF4B5563);
                canvas.drawText("获取二维码中...", qrBoxRect.centerX(), qrBoxRect.centerY() + 5f, textPaint);
            }
            if (qrExpired) {
                paint.setColor(0xCC0B0E14);
                canvas.drawRoundRect(qrBoxRect, 14f, 14f, paint);
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(15f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFFFFFFFF);
                canvas.drawText("二维码已失效", qrBoxRect.centerX(), qrBoxRect.centerY() - 6f, textPaint);
                textPaint.setTextSize(12.5f);
                textPaint.setColor(0xFF4ADE80);
                canvas.drawText("轻触刷新", qrBoxRect.centerX(), qrBoxRect.centerY() + 18f, textPaint);
            }

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(20f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF7F4EE);
            canvas.drawText("扫码登录 QQ 音乐", 394f, 114f, textPaint);

            drawModalPill(canvas, qrChQqRect, "手机 QQ", "qq".equals(qrChannel));
            drawModalPill(canvas, qrChWxRect, "微信扫码", "wechat".equals(qrChannel));

            int dotColor = qrExpired ? 0xFFEF4444 : (qrScanned ? 0xFFF59E0B : 0xFF34D399);
            paint.setColor(dotColor);
            canvas.drawCircle(404f, 214f, 4.5f, paint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(14.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF3F4F6);
            canvas.drawText(TextUtils.ellipsize(qrStatusText, textPaint, 252f, TextUtils.TruncateAt.END).toString(),
                    418f, 219f, textPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(12f);
            textPaint.setColor(0xFF9EA6B8);
            canvas.drawText("凭据仅存于音箱本机，自动同步", 394f, 254f, textPaint);
            canvas.drawText("「我喜欢」、日推与收藏歌单。", 394f, 274f, textPaint);

            drawModalBtn(canvas, qrRefreshBtn, "刷新二维码", false);
            drawModalBtn(canvas, qrCloseBtn, "关闭", true);
        }

        private void drawAccountOverlay(Canvas canvas) {
            drawModalBackdropAndFrame(canvas);

            MusicModels.UserProfile prof = userProfile;
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(22f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFF7F4EE);
            canvas.drawText(prof != null ? prof.nickname : "已登录", modalCardRect.centerX(), 156f, textPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(13.5f);
            textPaint.setColor(0xFF9EA6B8);
            String ch = (prof != null && "wechat".equals(prof.loginChannel)) ? "微信通道" : "QQ 通道";
            String vip = (prof != null && !prof.vipLabel.isEmpty()) ? prof.vipLabel : "普通账号";
            canvas.drawText(ch + " · ID " + (prof != null ? prof.maskedUin() : "") + " · " + vip,
                    modalCardRect.centerX(), 192f, textPaint);

            textPaint.setColor(0xFF34D399);
            canvas.drawText("官方直连已就绪 · 支持本机独立外放", modalCardRect.centerX(), 232f, textPaint);

            drawModalBtn(canvas, accSyncBtn, "同步我的歌单", false);
            drawModalBtn(canvas, accSwitchBtn, "扫码换号", false);
            drawModalBtn(canvas, accLogoutBtn, "退出登录", true);
            drawModalCloseCross(canvas);
        }

        private void drawSettingsOverlay(Canvas canvas) {
            drawModalBackdropAndFrame(canvas);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(18f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF7F4EE);
            canvas.drawText("控制中心", 160f, 114f, textPaint);

            // 音量条与纯矢量调节钮（杜绝老旧拟物 Emoji）
            drawModalBtn(canvas, setVolDownBtn, "", false);
            drawControlVector(canvas, "vol_down", setVolDownBtn.centerX(), setVolDownBtn.centerY(), 0xFFF7F4EE);
            drawModalBtn(canvas, setVolUpBtn, "", false);
            drawControlVector(canvas, "vol_up", setVolUpBtn.centerX(), setVolUpBtn.centerY(), 0xFFF7F4EE);

            float barL = 252f;
            float barR = 548f;
            float barY = 170f;
            int vol = localAudio.getVolume();
            int maxVol = localAudio.getMaxVolume();
            tempRect.set(barL, barY - 4f, barR, barY + 4f);
            paint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(tempRect, 4f, 4f, paint);
            float vRatio = Math.max(0f, Math.min(1f, vol / (float) maxVol));
            if (vRatio > 0f) {
                tempRect.set(barL, barY - 4f, barL + (barR - barL) * vRatio, barY + 4f);
                paint.setColor(smoothPriColor);
                canvas.drawRoundRect(tempRect, 4f, 4f, paint);
            }
            textPaint.setTypeface(tfMono);
            textPaint.setTextSize(12f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFD1D5DB);
            canvas.drawText("本机音量 " + vol + " / " + maxVol, (barL + barR) * 0.5f, barY - 14f, textPaint);

            // 护眼亮度三档
            drawModalPill(canvas, setBriLowBtn, "微光 16%", Math.abs(currentBrightness - 0.16f) < 0.05f);
            drawModalPill(canvas, setBriMidBtn, "标准 55%", Math.abs(currentBrightness - 0.55f) < 0.05f);
            drawModalPill(canvas, setBriHighBtn, "明亮 95%", Math.abs(currentBrightness - 0.95f) < 0.05f);

            drawModalBtn(canvas, setRefreshBtn, "↻ 刷新推荐与歌单", false);
            drawModalBtn(canvas, setHomeBtn, "返回小爱桌面", true);
            drawModalCloseCross(canvas);
        }

        private void drawModalBackdropAndFrame(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(0xC4030509);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);

            paint.setColor(0xF4101520);
            canvas.drawRoundRect(modalCardRect, 20f, 20f, paint);
            borderPaint.setStrokeWidth(1.2f);
            borderPaint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(modalCardRect, 20f, 20f, borderPaint);
        }

        private void drawModalCloseCross(Canvas canvas) {
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(17f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFF9EA6B8);
            canvas.drawText("✕", accCloseBtn.centerX(), accCloseBtn.centerY() + 6f, textPaint);
        }

        private void drawModalPill(Canvas canvas, RectF r, String text, boolean active) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? 0x3334D399 : 0xFF182030);
            canvas.drawRoundRect(r, 12f, 12f, paint);
            borderPaint.setStrokeWidth(1.1f);
            borderPaint.setColor(active ? 0xFF34D399 : 0x20FFFFFF);
            canvas.drawRoundRect(r, 12f, 12f, borderPaint);
            textPaint.setTypeface(active ? tfMedium : tfRegular);
            textPaint.setTextSize(13f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(active ? 0xFFA7F3D0 : 0xFFD1D5DB);
            canvas.drawText(text, r.centerX(), r.centerY() + 4.8f, textPaint);
        }

        private void drawModalBtn(Canvas canvas, RectF r, String text, boolean danger) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(danger ? 0x2EEF4444 : 0xFF1B2436);
            canvas.drawRoundRect(r, 12f, 12f, paint);
            borderPaint.setStrokeWidth(1f);
            borderPaint.setColor(danger ? 0x66EF4444 : 0x24FFFFFF);
            canvas.drawRoundRect(r, 12f, 12f, borderPaint);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(13.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(danger ? 0xFFFCA5A5 : 0xFFF7F4EE);
            canvas.drawText(text, r.centerX(), r.centerY() + 4.8f, textPaint);
        }

        // ==================== 基础图形与矢量工具 ====================

        private void drawCenterCropBitmap(Canvas canvas, Bitmap bmp, RectF dst) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            float dw = dst.width();
            float dh = dst.height();
            if (bw <= 0 || bh <= 0 || dw <= 0f || dh <= 0f) {
                return;
            }
            float targetRatio = dw / dh;
            float bmpRatio = bw / (float) bh;
            if (bmpRatio > targetRatio) {
                int cropW = Math.max(1, Math.round(bh * targetRatio));
                int left = (bw - cropW) / 2;
                srcRect.set(left, 0, left + cropW, bh);
            } else {
                int cropH = Math.max(1, Math.round(bw / targetRatio));
                int top = (bh - cropH) / 2;
                srcRect.set(0, top, bw, top + cropH);
            }
            dstRect.set(dst);
            canvas.drawBitmap(bmp, srcRect, dstRect, paint);
        }

        private void drawControlVector(Canvas canvas, String iconKey, float cx, float cy, int fg) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(fg);
            borderPaint.setColor(fg);
            borderPaint.setStrokeCap(Paint.Cap.ROUND);
            borderPaint.setStrokeJoin(Paint.Join.ROUND);

            if ("play".equals(iconKey)) {
                iconPath.reset();
                iconPath.moveTo(cx - 7.5f, cy - 11.5f);
                iconPath.lineTo(cx + 12.5f, cy);
                iconPath.lineTo(cx - 7.5f, cy + 11.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
            } else if ("pause".equals(iconKey)) {
                tempRect.set(cx - 9f, cy - 10.5f, cx - 3.2f, cy + 10.5f);
                canvas.drawRoundRect(tempRect, 2.2f, 2.2f, paint);
                tempRect.set(cx + 3.2f, cy - 10.5f, cx + 9f, cy + 10.5f);
                canvas.drawRoundRect(tempRect, 2.2f, 2.2f, paint);
            } else if ("prev".equals(iconKey)) {
                tempRect.set(cx - 11.5f, cy - 8.5f, cx - 8.8f, cy + 8.5f);
                canvas.drawRoundRect(tempRect, 1.3f, 1.3f, paint);
                iconPath.reset();
                iconPath.moveTo(cx + 1.5f, cy - 8.5f);
                iconPath.lineTo(cx - 8f, cy);
                iconPath.lineTo(cx + 1.5f, cy + 8.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
                iconPath.reset();
                iconPath.moveTo(cx + 11.5f, cy - 8.5f);
                iconPath.lineTo(cx + 2f, cy);
                iconPath.lineTo(cx + 11.5f, cy + 8.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
            } else if ("next".equals(iconKey)) {
                tempRect.set(cx + 8.8f, cy - 8.5f, cx + 11.5f, cy + 8.5f);
                canvas.drawRoundRect(tempRect, 1.3f, 1.3f, paint);
                iconPath.reset();
                iconPath.moveTo(cx - 1.5f, cy - 8.5f);
                iconPath.lineTo(cx + 8f, cy);
                iconPath.lineTo(cx - 1.5f, cy + 8.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
                iconPath.reset();
                iconPath.moveTo(cx - 11.5f, cy - 8.5f);
                iconPath.lineTo(cx - 2f, cy);
                iconPath.lineTo(cx - 11.5f, cy + 8.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
            } else if ("vol_down".equals(iconKey)) {
                iconPath.reset();
                iconPath.moveTo(cx - 11f, cy - 3.8f);
                iconPath.lineTo(cx - 6.5f, cy - 3.8f);
                iconPath.lineTo(cx - 1f, cy - 9f);
                iconPath.lineTo(cx - 1f, cy + 9f);
                iconPath.lineTo(cx - 6.5f, cy + 3.8f);
                iconPath.lineTo(cx - 11f, cy + 3.8f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
                borderPaint.setStrokeWidth(2.2f);
                canvas.drawLine(cx + 4f, cy, cx + 11.5f, cy, borderPaint);
            } else if ("vol_up".equals(iconKey)) {
                iconPath.reset();
                iconPath.moveTo(cx - 12f, cy - 3.8f);
                iconPath.lineTo(cx - 7.5f, cy - 3.8f);
                iconPath.lineTo(cx - 2f, cy - 9f);
                iconPath.lineTo(cx - 2f, cy + 9f);
                iconPath.lineTo(cx - 7.5f, cy + 3.8f);
                iconPath.lineTo(cx - 12f, cy + 3.8f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
                borderPaint.setStrokeWidth(2.1f);
                arcRect.set(cx - 2.5f, cy - 6f, cx + 6f, cy + 6f);
                canvas.drawArc(arcRect, -48f, 96f, false, borderPaint);
                canvas.drawLine(cx + 7.5f, cy, cx + 14f, cy, borderPaint);
                canvas.drawLine(cx + 10.75f, cy - 3.2f, cx + 10.75f, cy + 3.2f, borderPaint);
            }
            borderPaint.setStrokeCap(Paint.Cap.BUTT);
            borderPaint.setStrokeJoin(Paint.Join.MITER);
        }

        private String formatMmSs(float totalSec) {
            int sec = Math.max(0, Math.round(totalSec));
            return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
        }

        private float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        private int lerpColor(int from, int to, float t) {
            int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
            int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
            int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
            return Color.rgb(r, g, b);
        }

        private int colorDiff(int a, int b) {
            return Math.abs(Color.red(a) - Color.red(b))
                    + Math.abs(Color.green(a) - Color.green(b))
                    + Math.abs(Color.blue(a) - Color.blue(b));
        }
    }
}







































