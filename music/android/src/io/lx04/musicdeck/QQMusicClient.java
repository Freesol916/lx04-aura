package io.lx04.musicdeck;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 纯 Android HttpURLConnection 实现的 QQ 音乐直连客户端（零 WebView、零三方库）。
 * 支持：
 * - 官方手机 QQ 扫码登录（ptlogin 5 步）与微信扫码登录（qrconnect 4 步）；
 * - 本地私有 SharedPreferences 会话持久化；
 * - 用户「我喜欢」/ 自建歌单 / 收藏歌单 / 每日 30 首 / 匿名精选推荐歌单；
 * - CgiGetVkey 轻量音质（M500 128k / C400 / M800）直链解析；
 * - LRC 歌词拉取与 Base64 解码。
 */
public final class QQMusicClient {
    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final String PREFS_NAME = "qq_music_session";
    private static final String KEY_COOKIE = "cookie";
    private static final String KEY_UIN = "uin";
    private static final String KEY_NICK = "nickname";
    private static final String KEY_VIP = "vip_label";
    private static final String KEY_CHANNEL = "channel";

    private static final String MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg?format=json";
    private static final String QQ_PT_APPID = "716027609";
    private static final String QQ_PT_DAID = "383";
    private static final String QQ_PT_AID = "100497308";
    private static final String QQ_PT_U1 = "https://graph.qq.com/oauth2.0/login_jump";
    private static final String QQ_AUTHORIZE_REDIRECT =
            "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/";

    private static final String WECHAT_APP_ID = "wx48db31d50e334801";
    private static final String WECHAT_CONNECT_URL = "https://open.weixin.qq.com/connect/qrconnect";
    private static final String WECHAT_QR_IMG_PREFIX = "https://open.weixin.qq.com/connect/qrcode/";
    private static final String WECHAT_POLL_URL = "https://lp.open.weixin.qq.com/connect/l/qrconnect";
    private static final String WECHAT_REDIRECT_URI =
            "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/";
    private static final String WECHAT_STYLE_HREF =
            "https://y.qq.com/mediastyle/music_v17/src/css/popup_wechat.css#wechat_redirect";

    private static final Pattern QUOTED_URL_PATTERN = Pattern.compile("'((?:https?)://[^\\s']*)'");
    private static final Pattern BARE_URL_PATTERN = Pattern.compile("https?://(?:ptlogin2|ssl\\.ptlogin2)\\.qq\\.com/[^\\s'\"]+");
    private static final Pattern CODE_PATTERN = Pattern.compile("[?&]code=([^&\"'\\s]+)");
    private static final Pattern WX_UUID_PATTERN = Pattern.compile("uuid=(.+?)\"");
    private static final Pattern WX_STATUS_PATTERN = Pattern.compile("window\\.wx_errcode=(\\d+);window\\.wx_code='([^']*)'");
    private static final Pattern BASE64_LIKELY_PATTERN = Pattern.compile("^[A-Za-z0-9+/=\\r\\n]+$");

    private final SharedPreferences prefs;
    private final Random random = new Random();

    public QQMusicClient(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public synchronized MusicModels.UserProfile getSavedProfile() {
        String cookie = prefs.getString(KEY_COOKIE, "");
        String uin = prefs.getString(KEY_UIN, "");
        String nick = prefs.getString(KEY_NICK, "");
        String vip = prefs.getString(KEY_VIP, "");
        String ch = prefs.getString(KEY_CHANNEL, "qq");
        boolean ok = !cookie.isEmpty() && !uin.isEmpty() && !extractMusicKey(parseCookieMap(cookie)).isEmpty();
        return new MusicModels.UserProfile(ok, uin, nick.isEmpty() ? ("QQ " + uin) : nick, vip, ch);
    }

    public synchronized String getSavedCookie() {
        return prefs.getString(KEY_COOKIE, "");
    }

    public synchronized void saveSession(String cookie, String uin, String nickname, String vipLabel, String channel) {
        prefs.edit()
                .putString(KEY_COOKIE, cookie == null ? "" : cookie)
                .putString(KEY_UIN, uin == null ? "" : uin)
                .putString(KEY_NICK, nickname == null ? "" : nickname)
                .putString(KEY_VIP, vipLabel == null ? "" : vipLabel)
                .putString(KEY_CHANNEL, channel == null ? "qq" : channel)
                .apply();
    }

    public synchronized void logout() {
        prefs.edit().clear().apply();
    }

    // ==================== 1. QQ 扫码登录（ptlogin 5 步） ====================

    public MusicModels.QrSession createQqQr() throws Exception {
        String url = "https://ssl.ptlogin2.qq.com/ptqrshow?appid=" + QQ_PT_APPID
                + "&e=2&l=M&s=3&d=72&v=4&t=" + random.nextDouble()
                + "&daid=" + QQ_PT_DAID
                + "&pt_3rd_aid=" + QQ_PT_AID
                + "&u1=" + URLEncoder.encode(QQ_PT_U1, "UTF-8");

        HttpResponse resp = httpGet(url, "https://xui.ptlogin2.qq.com/", "", true, 10000);
        if (resp.status < 200 || resp.status >= 300 || resp.body == null || resp.body.length == 0) {
            throw new IllegalStateException("获取 QQ 二维码失败 (" + resp.status + ")");
        }
        Map<String, String> cookies = new LinkedHashMap<String, String>();
        mergeCookies(cookies, resp.setCookies);
        String qrsig = cookies.get("qrsig");
        if (qrsig == null || qrsig.isEmpty()) {
            throw new IllegalStateException("响应缺少 qrsig");
        }
        String ptqrtoken = String.valueOf(MusicModels.hash33(qrsig));
        return new MusicModels.QrSession("qq", qrsig, ptqrtoken, "", resp.body);
    }

    public MusicModels.QrPollResult pollQqQr(MusicModels.QrSession session) {
        if (session == null || session.qrsig.isEmpty()) {
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.EXPIRED, "会话无效，请刷新二维码", "", "", "", "qq");
        }
        try {
            Map<String, String> cookieMap = new LinkedHashMap<String, String>();
            cookieMap.put("qrsig", session.qrsig);
            String ptqrtoken = session.ptqrtoken.isEmpty()
                    ? String.valueOf(MusicModels.hash33(session.qrsig))
                    : session.ptqrtoken;

            String pollUrl = "https://ssl.ptlogin2.qq.com/ptqrlogin?u1=" + URLEncoder.encode(QQ_PT_U1, "UTF-8")
                    + "&ptqrtoken=" + ptqrtoken
                    + "&ptredirect=0&h=1&t=1&g=1&from_ui=1&ptlang=2052"
                    + "&action=0-0-" + System.currentTimeMillis()
                    + "&js_ver=23111510&js_type=1&login_sig=&pt_uistyle=40"
                    + "&aid=" + QQ_PT_APPID
                    + "&daid=" + QQ_PT_DAID
                    + "&pt_3rd_aid=" + QQ_PT_AID;

            HttpResponse pollResp = httpGet(pollUrl, "https://xui.ptlogin2.qq.com/", cookieMapToHeader(cookieMap), true, 9000);
            mergeCookies(cookieMap, pollResp.setCookies);
            String data = pollResp.text();

            boolean expired = (data.contains("已失效") || data.contains("已过期")) && !data.contains("未失效");
            boolean scanned = data.contains("二维码认证中") || data.contains("扫描成功") || data.contains("已扫描");
            boolean success = data.contains("登录成功") || data.contains("登陆成功");

            if (!success) {
                if (expired) {
                    return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.EXPIRED, "二维码已过期，请刷新", "", "", "", "qq");
                }
                if (scanned) {
                    return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.SCANNED, "已扫码，请在手机 QQ 上确认", "", "", "", "qq");
                }
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "请使用手机 QQ 扫描二维码", "", "", "", "qq");
            }

            // 提取 checkSigUrl 与 checkSigUin
            String checkSigUrl = "";
            Matcher qm = QUOTED_URL_PATTERN.matcher(data);
            if (qm.find()) {
                checkSigUrl = qm.group(1);
            } else {
                Matcher bm = BARE_URL_PATTERN.matcher(data);
                if (bm.find()) {
                    checkSigUrl = bm.group(0);
                }
            }
            if (checkSigUrl.isEmpty()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "未获取到认证跳转地址", "", "", "", "qq");
            }
            String checkSigUin = "";
            try {
                String u = Uri.parse(checkSigUrl).getQueryParameter("uin");
                if (u != null) {
                    checkSigUin = u.replaceAll("\\D", "");
                }
            } catch (Exception ignored) {
            }

            // 第 3 步：GET checkSigUrl（手动跟 1 跳拿到 p_skey）
            HttpResponse sigResp = httpGet(checkSigUrl, "https://xui.ptlogin2.qq.com/", cookieMapToHeader(cookieMap), false, 12000);
            mergeCookies(cookieMap, sigResp.setCookies);
            if (sigResp.status >= 300 && sigResp.status < 400 && !sigResp.location.isEmpty()) {
                String resolved = resolveUrl(checkSigUrl, sigResp.location);
                HttpResponse hop = httpGet(resolved, checkSigUrl, cookieMapToHeader(cookieMap), false, 12000);
                mergeCookies(cookieMap, hop.setCookies);
            }
            String pSkey = cookieMap.get("p_skey");
            if (pSkey == null || pSkey.isEmpty()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "认证交换缺少 p_skey，请重试", "", "", "", "qq");
            }
            int gtk = MusicModels.getGtk(pSkey);

            // 第 4 步：POST authorize 获取 OAuth code
            String form = "response_type=code"
                    + "&client_id=" + QQ_PT_AID
                    + "&redirect_uri=" + URLEncoder.encode(QQ_AUTHORIZE_REDIRECT, "UTF-8")
                    + "&scope=" + URLEncoder.encode("get_user_info,get_app_friends", "UTF-8")
                    + "&state=state&switch=&from_ptlogin=1&src=1&update_auth=1&openapi=1010_1030"
                    + "&g_tk=" + gtk
                    + "&auth_time=" + System.currentTimeMillis()
                    + "&ui=" + UUID.randomUUID().toString().toUpperCase(Locale.US);

            HttpResponse authResp = httpPost(
                    "https://graph.qq.com/oauth2.0/authorize",
                    "https://graph.qq.com/",
                    "https://graph.qq.com",
                    "application/x-www-form-urlencoded",
                    cookieMapToHeader(cookieMap),
                    form,
                    false,
                    12000
            );
            mergeCookies(cookieMap, authResp.setCookies);
            String location = authResp.location;
            int hops = 0;
            String curBase = "https://graph.qq.com/oauth2.0/authorize";
            while (authResp.status >= 300 && authResp.status < 400 && !location.isEmpty()
                    && !CODE_PATTERN.matcher(location).find() && hops < 4) {
                hops++;
                String nextUrl = resolveUrl(curBase, location);
                curBase = nextUrl;
                authResp = httpGet(nextUrl, "https://graph.qq.com/", cookieMapToHeader(cookieMap), false, 12000);
                mergeCookies(cookieMap, authResp.setCookies);
                location = authResp.location;
                if (!CODE_PATTERN.matcher(location).find()) {
                    Matcher bodyCode = CODE_PATTERN.matcher(authResp.text());
                    if (bodyCode.find()) {
                        location = "x?code=" + bodyCode.group(1);
                    }
                }
            }
            Matcher cm = CODE_PATTERN.matcher(location);
            if (!cm.find()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "授权未返回 code (" + authResp.status + ")", "", "", "", "qq");
            }
            String code = Uri.decode(cm.group(1));

            // 第 5 步：musicu QQConnectLogin.LoginServer.QQLogin 换 qm_keyst
            JSONObject fcg = new JSONObject();
            JSONObject comm = new JSONObject();
            comm.put("g_tk", gtk);
            comm.put("platform", "yqq");
            comm.put("ct", 24);
            comm.put("cv", 0);
            JSONObject req = new JSONObject();
            req.put("module", "QQConnectLogin.LoginServer");
            req.put("method", "QQLogin");
            JSONObject param = new JSONObject();
            param.put("code", code);
            req.put("param", param);
            fcg.put("comm", comm);
            fcg.put("req", req);

            HttpResponse loginResp = httpPost(
                    "https://u.y.qq.com/cgi-bin/musicu.fcg",
                    "https://y.qq.com/",
                    "https://y.qq.com",
                    "application/x-www-form-urlencoded",
                    cookieMapToHeader(cookieMap),
                    fcg.toString(),
                    true,
                    12000
            );
            mergeCookies(cookieMap, loginResp.setCookies);

            JSONObject loginJson = safeJson(loginResp.text());
            JSONObject dataNode = loginJson.optJSONObject("req") != null
                    ? loginJson.optJSONObject("req").optJSONObject("data") : null;
            if (dataNode != null) {
                String mk = dataNode.optString("musickey", "");
                if (!mk.isEmpty()) {
                    cookieMap.put("qm_keyst", mk);
                }
                String qmk = dataNode.optString("qqmusic_key", "");
                if (!qmk.isEmpty()) {
                    cookieMap.put("qqmusic_key", qmk);
                }
                String musicId = normalizeDigits(dataNode.optString("musicid", dataNode.optString("uin", "")));
                if (!musicId.isEmpty() && !cookieMap.containsKey("uin") && !cookieMap.containsKey("p_uin")) {
                    cookieMap.put("uin", "o" + musicId);
                }
                if (!musicId.isEmpty()) {
                    cookieMap.put("str_musicid", musicId);
                }
            }

            cookieMap.remove("tmeLoginType");
            cookieMap.remove("wxuin");
            cookieMap.put("login_type", "1");
            if (!checkSigUin.isEmpty()) {
                cookieMap.put("uin", "o" + checkSigUin);
                if (!cookieMap.containsKey("qqmusic_uin")) {
                    cookieMap.put("qqmusic_uin", "o" + checkSigUin);
                }
            }

            String musicKey = extractMusicKey(cookieMap);
            String finalUin = extractUin(cookieMap);
            if (musicKey.isEmpty() || finalUin.isEmpty()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "未拿到播放票据 qm_keyst", "", "", "", "qq");
            }

            String finalCookie = cookieMapToHeader(cookieMap);
            saveSession(finalCookie, finalUin, "QQ " + finalUin, "", "qq");
            MusicModels.UserProfile prof = fetchAndRefreshUserProfile();
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.SUCCESS, "登录成功", finalCookie, finalUin, prof.nickname, "qq");
        } catch (Exception e) {
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "网络等待中...", "", "", "", "qq");
        }
    }

    // ==================== 2. 微信扫码登录（qrconnect 4 步） ====================

    public MusicModels.QrSession createWechatQr() throws Exception {
        String url = WECHAT_CONNECT_URL
                + "?appid=" + WECHAT_APP_ID
                + "&redirect_uri=" + URLEncoder.encode(WECHAT_REDIRECT_URI, "UTF-8")
                + "&response_type=code&scope=snsapi_login&state=STATE"
                + "&href=" + URLEncoder.encode(WECHAT_STYLE_HREF, "UTF-8");
        HttpResponse page = httpGet(url, "https://y.qq.com/", "", true, 12000);
        Matcher m = WX_UUID_PATTERN.matcher(page.text());
        if (!m.find()) {
            throw new IllegalStateException("未拿到微信扫码 UUID");
        }
        String uuid = m.group(1);
        HttpResponse img = httpGet(WECHAT_QR_IMG_PREFIX + uuid, WECHAT_CONNECT_URL, "", true, 12000);
        if (img.status < 200 || img.status >= 300 || img.body == null || img.body.length == 0) {
            throw new IllegalStateException("获取微信二维码图片失败");
        }
        return new MusicModels.QrSession("wechat", uuid, uuid, uuid, img.body);
    }

    public MusicModels.QrPollResult pollWechatQr(MusicModels.QrSession session) {
        if (session == null || session.uuid.isEmpty()) {
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.EXPIRED, "微信二维码失效，请刷新", "", "", "", "wechat");
        }
        try {
            String pollUrl = WECHAT_POLL_URL + "?uuid=" + URLEncoder.encode(session.uuid, "UTF-8")
                    + "&_=" + System.currentTimeMillis();
            HttpResponse resp = httpGet(pollUrl, "https://open.weixin.qq.com/", "", true, 3500);
            Matcher m = WX_STATUS_PATTERN.matcher(resp.text());
            if (!m.find()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "等待微信扫码...", "", "", "", "wechat");
            }
            int errCode = Integer.parseInt(m.group(1));
            String wxCode = m.group(2);
            if (errCode == 408) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "请使用手机微信扫描二维码", "", "", "", "wechat");
            }
            if (errCode == 404) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.SCANNED, "已扫码，请在微信上确认登录", "", "", "", "wechat");
            }
            if (errCode == 402) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.EXPIRED, "微信二维码已过期，请刷新", "", "", "", "wechat");
            }
            if (errCode == 403) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.CANCELLED, "已在手机端取消登录", "", "", "", "wechat");
            }
            if (errCode != 405 || wxCode.isEmpty()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "等待确认...", "", "", "", "wechat");
            }

            // 第 4 步：微信 code 换 QQ 音乐凭据
            JSONObject payload = new JSONObject();
            JSONObject comm = new JSONObject();
            comm.put("ct", 11);
            comm.put("cv", 14090008);
            comm.put("v", 14090008);
            comm.put("tmeAppID", "qqmusic");
            comm.put("tmeLoginType", 1);
            JSONObject req = new JSONObject();
            req.put("module", "music.login.LoginServer");
            req.put("method", "Login");
            JSONObject param = new JSONObject();
            param.put("code", wxCode);
            param.put("strAppid", WECHAT_APP_ID);
            req.put("param", param);
            payload.put("comm", comm);
            payload.put("req", req);

            HttpResponse exResp = httpPost(
                    MUSICU_URL,
                    "https://y.qq.com/",
                    "https://y.qq.com",
                    "application/json;charset=UTF-8",
                    "",
                    payload.toString(),
                    true,
                    12000
            );
            JSONObject exJson = safeJson(exResp.text());
            JSONObject data = exJson.optJSONObject("req") != null
                    ? exJson.optJSONObject("req").optJSONObject("data") : null;
            if (data == null) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "微信凭据交换无数据", "", "", "", "wechat");
            }
            String musicKey = data.optString("musickey", "");
            String strMusicId = data.optString("str_musicid", "").trim();
            String rawMusicId = data.optString("musicid", "").trim();
            String accountId = (!strMusicId.isEmpty() && !"0".equals(strMusicId)) ? strMusicId
                    : ((!rawMusicId.isEmpty() && !"0".equals(rawMusicId)) ? rawMusicId : "");
            String digits = normalizeDigits(accountId);
            if (musicKey.isEmpty() || digits.isEmpty()) {
                return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.ERROR, "微信登录未返回音乐凭证", "", "", "", "wechat");
            }

            Map<String, String> cookieMap = new LinkedHashMap<String, String>();
            cookieMap.put("login_type", "2");
            cookieMap.put("wxuin", digits);
            cookieMap.put("uin", "o" + digits);
            cookieMap.put("qqmusic_uin", "o" + digits);
            cookieMap.put("qm_keyst", musicKey);
            cookieMap.put("qqmusic_key", musicKey);
            cookieMap.put("tmeLoginType", "1");
            cookieMap.put("str_musicid", accountId);

            String finalCookie = cookieMapToHeader(cookieMap);
            saveSession(finalCookie, digits, "微信 " + digits, "", "wechat");
            MusicModels.UserProfile prof = fetchAndRefreshUserProfile();
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.SUCCESS, "登录成功", finalCookie, digits, prof.nickname, "wechat");
        } catch (Exception e) {
            return new MusicModels.QrPollResult(MusicModels.QrPollResult.Status.WAIT, "请使用手机微信扫描二维码", "", "", "", "wechat");
        }
    }

    // ==================== 3. 用户资料与歌单/推荐接口 ====================

    public MusicModels.UserProfile fetchAndRefreshUserProfile() {
        MusicModels.UserProfile saved = getSavedProfile();
        if (!saved.loggedIn) {
            return saved;
        }
        String cookie = getSavedCookie();
        String uin = saved.uin;
        String nick = saved.nickname;
        String vipLabel = saved.vipLabel;

        try {
            String url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg"
                    + "?cid=205360838&userid=" + URLEncoder.encode(uin, "UTF-8")
                    + "&reqfrom=1&g_tk=5381&loginUin=" + URLEncoder.encode(uin, "UTF-8")
                    + "&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0";
            HttpResponse resp = httpGet(url, "https://y.qq.com/", cookie, true, 9000);
            JSONObject body = safeJson(resp.text());
            int code = body.optInt("code", 0);
            if (isAuthRejectedCode(code)) {
                return new MusicModels.UserProfile(false, uin, nick, "", saved.loginChannel);
            }
            JSONObject data = body.optJSONObject("data");
            JSONObject creator = data != null ? data.optJSONObject("creator") : null;
            if (creator != null) {
                String n = creator.optString("nick", "");
                if (!n.isEmpty()) {
                    nick = MusicModels.decodeHtmlEntities(n);
                }
            }
        } catch (Exception ignored) {
        }

        // 查询 VIP 状态
        try {
            JSONObject req0 = new JSONObject();
            req0.put("module", "userInfo.VipQueryServer");
            req0.put("method", "SRFVipQuery_V2");
            JSONObject param = new JSONObject();
            JSONArray uinArr = new JSONArray();
            uinArr.put(uin);
            param.put("uin_list", uinArr);
            req0.put("param", param);
            JSONObject json = callMusicu("req_0", req0, cookie, null);
            JSONObject block = json.optJSONObject("req_0");
            JSONObject bData = block != null ? block.optJSONObject("data") : null;
            JSONObject infoMap = bData != null ? bData.optJSONObject("infoMap") : null;
            if (infoMap != null) {
                JSONObject info = infoMap.optJSONObject(uin);
                if (info == null && infoMap.length() > 0) {
                    String firstKey = infoMap.keys().next();
                    info = infoMap.optJSONObject(firstKey);
                }
                if (info != null) {
                    int superVip = info.optInt("iSuperVip", 0);
                    int green = info.optInt("iGreenDiamondLevel", 0);
                    int vipType = info.optInt("vipType", 0);
                    if (superVip > 0) {
                        vipLabel = "SVIP";
                    } else if (green > 0 || vipType > 0) {
                        vipLabel = "VIP";
                    } else {
                        vipLabel = "普通";
                    }
                }
            }
        } catch (Exception ignored) {
        }

        saveSession(cookie, uin, nick, vipLabel, saved.loginChannel);
        return new MusicModels.UserProfile(true, uin, nick, vipLabel, saved.loginChannel);
    }

    /** 拉取匿名可用的精选推荐歌单 */
    public List<MusicModels.PlaylistItem> fetchRecommendPlaylists(int limit) {
        List<MusicModels.PlaylistItem> out = new ArrayList<MusicModels.PlaylistItem>();
        try {
            JSONObject req0 = new JSONObject();
            req0.put("module", "music.playlist.PlaylistSquare");
            req0.put("method", "GetRecommendFeed");
            JSONObject param = new JSONObject();
            param.put("From", 0);
            param.put("Size", Math.max(4, Math.min(30, limit)));
            req0.put("param", param);

            JSONObject json = callMusicu("req_0", req0, getSavedCookie(), null);
            JSONObject data = json.optJSONObject("req_0") != null
                    ? json.optJSONObject("req_0").optJSONObject("data") : null;
            JSONArray list = data != null ? data.optJSONArray("List") : null;
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject entry = list.optJSONObject(i);
                    JSONObject pl = entry != null ? entry.optJSONObject("Playlist") : null;
                    JSONObject basic = pl != null ? pl.optJSONObject("basic") : null;
                    if (basic == null) {
                        continue;
                    }
                    long tid = basic.optLong("tid", 0L);
                    if (tid <= 0L) {
                        continue;
                    }
                    String title = MusicModels.decodeHtmlEntities(basic.optString("title", "精选歌单"));
                    JSONObject coverObj = basic.optJSONObject("cover");
                    String cover = coverObj != null
                            ? firstNonEmpty(
                            coverObj.optString("default_url", ""),
                            coverObj.optString("medium_url", ""),
                            coverObj.optString("small_url", ""))
                            : "";
                    int cnt = basic.optInt("song_cnt", 0);
                    out.add(new MusicModels.PlaylistItem(String.valueOf(tid), "", title, cover, cnt, false, "recommend"));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 拉取已登录用户的「我喜欢」+ 自建 + 收藏 + 每日 30 首 */
    public List<MusicModels.PlaylistItem> fetchUserPlaylists() {
        List<MusicModels.PlaylistItem> out = new ArrayList<MusicModels.PlaylistItem>();
        MusicModels.UserProfile profile = getSavedProfile();
        if (!profile.loggedIn) {
            return out;
        }
        String cookie = getSavedCookie();
        String uin = profile.uin;
        Set<String> seenKeys = new LinkedHashSet<String>();

        // 1. 置顶「我喜欢」与「每日 30 首」
        seenKeys.add("dir:201");
        out.add(new MusicModels.PlaylistItem("201", "201", "我喜欢", "", 0, false, "liked"));
        seenKeys.add("dir:202");
        out.add(new MusicModels.PlaylistItem("202", "202", "每日 30 首", "", 30, false, "daily"));

        // 2. 自建歌单 GetPlaylistByUin
        try {
            JSONObject req0 = new JSONObject();
            req0.put("module", "music.musicasset.PlaylistBaseRead");
            req0.put("method", "GetPlaylistByUin");
            JSONObject param = new JSONObject();
            param.put("uin", uin);
            req0.put("param", param);
            JSONObject json = callMusicu("req_0", req0, cookie, null);
            JSONObject block = json.optJSONObject("req_0");
            JSONObject data = block != null ? block.optJSONObject("data") : null;
            JSONArray arr = data != null ? firstArray(data, "v_playlist", "vPlaylist", "playlist", "list") : null;
            appendPlaylistsFromArray(arr, false, seenKeys, out);
        } catch (Exception ignored) {
        }

        // 3. 收藏歌单 CgiGetPlaylistFavInfo
        try {
            JSONObject req0 = new JSONObject();
            req0.put("module", "music.musicasset.PlaylistFavRead");
            req0.put("method", "CgiGetPlaylistFavInfo");
            JSONObject param = new JSONObject();
            param.put("uin", uin);
            param.put("offset", 0);
            param.put("size", 80);
            req0.put("param", param);
            JSONObject json = callMusicu("req_0", req0, cookie, null);
            JSONObject block = json.optJSONObject("req_0");
            JSONObject data = block != null ? block.optJSONObject("data") : null;
            JSONArray arr = data != null ? firstArray(data, "v_list", "vList", "list", "cdlist") : null;
            appendPlaylistsFromArray(arr, true, seenKeys, out);
        } catch (Exception ignored) {
        }

        return out;
    }

    /** 拉取歌单曲目列表（分页拉取全量，避免只显示前 120 首） */
    public List<MusicModels.SongItem> fetchPlaylistSongs(MusicModels.PlaylistItem playlist, boolean sortFreeFirst) {
        if (playlist == null) {
            return new ArrayList<MusicModels.SongItem>();
        }
        String cookie = getSavedCookie();
        String dirId = playlist.dirId;
        String tid = playlist.id;
        List<MusicModels.SongItem> songs = new ArrayList<MusicModels.SongItem>();

        if ("201".equals(dirId) || "201".equals(tid)) {
            songs = fetchLikedPlaylistSongs(cookie);
        } else if ("202".equals(dirId) || "202".equals(tid)) {
            songs = fetchDailySongs(cookie);
        } else {
            if (!dirId.isEmpty()) {
                songs = fetchDirSongs(dirId, cookie);
            }
            if (songs.isEmpty() && !tid.isEmpty()) {
                songs = fetchUniformDissSongs(tid, cookie, playlist.trackCount);
            }
            if (songs.isEmpty() && !tid.isEmpty()) {
                songs = fetchUccDissSongs(tid, cookie);
            }
        }

        Log.i("LX04Music", "playlist '" + playlist.name + "' expect=" + playlist.trackCount
                + " got=" + songs.size());

        if (sortFreeFirst && songs.size() > 1) {
            List<MusicModels.SongItem> freeList = new ArrayList<MusicModels.SongItem>();
            List<MusicModels.SongItem> vipList = new ArrayList<MusicModels.SongItem>();
            for (MusicModels.SongItem s : songs) {
                if (!s.vipOnly) {
                    freeList.add(s);
                } else {
                    vipList.add(s);
                }
            }
            if (!freeList.isEmpty()) {
                List<MusicModels.SongItem> merged = new ArrayList<MusicModels.SongItem>(songs.size());
                merged.addAll(freeList);
                merged.addAll(vipList);
                return merged;
            }
        }
        return songs;
    }

    /** 解析歌曲播放地址（仅请求省流稳态 MP3/M4A 档位：M500 -> C400 -> M800） */
    public MusicModels.PlayUrlResult resolvePlayUrl(MusicModels.SongItem song) {
        if (song == null || song.mid.isEmpty()) {
            return new MusicModels.PlayUrlResult(false, "", "", "歌曲信息不完整", false);
        }
        String cookie = getSavedCookie();
        Map<String, String> cmap = parseCookieMap(cookie);
        String uin = extractUin(cmap);
        if (uin.isEmpty()) {
            uin = "0";
        }
        String musicKey = extractMusicKey(cmap);
        boolean hasSession = !"0".equals(uin) && !musicKey.isEmpty();

        String mmid = !song.mediaMid.isEmpty() ? song.mediaMid : song.mid;
        String[] filenames = new String[]{
                "M500" + mmid + ".mp3",
                "C400" + mmid + ".m4a",
                "M800" + mmid + ".mp3"
        };
        String[] labels = new String[]{"MP3 128k", "M4A 128k", "MP3 320k"};

        try {
            String guid = String.valueOf(10000000 + random.nextInt(89999999));
            JSONArray songmids = new JSONArray();
            JSONArray songtypes = new JSONArray();
            JSONArray fnArr = new JSONArray();
            for (String fn : filenames) {
                songmids.put(song.mid);
                songtypes.put(0);
                fnArr.put(fn);
            }

            JSONObject param = new JSONObject();
            param.put("guid", guid);
            param.put("songmid", songmids);
            param.put("songtype", songtypes);
            param.put("uin", uin);
            param.put("loginflag", 1);
            param.put("platform", "20");
            param.put("filename", fnArr);

            JSONObject req0 = new JSONObject();
            req0.put("module", "vkey.GetVkeyServer");
            req0.put("method", "CgiGetVkey");
            req0.put("param", param);

            JSONObject json = callMusicu("req_0", req0, cookie, null);
            JSONObject data = json.optJSONObject("req_0") != null
                    ? json.optJSONObject("req_0").optJSONObject("data") : null;
            if (data != null) {
                JSONArray infos = data.optJSONArray("midurlinfo");
                JSONArray sips = data.optJSONArray("sip");
                String sip = (sips != null && sips.length() > 0 && !sips.optString(0, "").isEmpty())
                        ? sips.optString(0) : "https://ws.stream.qqmusic.qq.com/";
                if (infos != null) {
                    for (int i = 0; i < infos.length(); i++) {
                        JSONObject info = infos.optJSONObject(i);
                        if (info == null) {
                            continue;
                        }
                        String purl = info.optString("purl", "").trim();
                        if (!purl.isEmpty()) {
                            String fullUrl = (purl.startsWith("http://") || purl.startsWith("https://"))
                                    ? purl : (sip + purl);
                            String qLabel = i < labels.length ? labels[i] : "标准音质";
                            return new MusicModels.PlayUrlResult(true, fullUrl, qLabel, "", false);
                        }
                    }
                }
            }
            String tip = hasSession
                    ? "该曲目受版权或绿钻 VIP 限制，无法播放"
                    : "VIP / 版权曲目，请扫码登录 QQ 音乐后试听";
            return new MusicModels.PlayUrlResult(false, "", "", tip, !hasSession);
        } catch (Exception e) {
            return new MusicModels.PlayUrlResult(false, "", "", "获取音频流失败，请检查网络", false);
        }
    }

    /** 拉取并解析同步歌词 */
    public List<MusicModels.LyricLine> fetchLyrics(MusicModels.SongItem song) {
        if (song == null || song.mid.isEmpty()) {
            return new ArrayList<MusicModels.LyricLine>();
        }
        String cookie = getSavedCookie();
        String rawLrc = "";

        try {
            JSONObject lyricReq = new JSONObject();
            lyricReq.put("module", "music.musichallSong.PlayLyricInfo");
            lyricReq.put("method", "GetPlayLyricInfo");
            JSONObject param = new JSONObject();
            param.put("songMID", song.mid);
            if (!song.id.isEmpty() && song.id.matches("\\d+")) {
                param.put("songID", Long.parseLong(song.id));
            }
            lyricReq.put("param", param);

            JSONObject json = callMusicu("lyric", lyricReq, cookie, null);
            JSONObject data = json.optJSONObject("lyric") != null
                    ? json.optJSONObject("lyric").optJSONObject("data") : null;
            if (data != null) {
                rawLrc = decodeQqLyricText(data.optString("lyric", ""));
            }
        } catch (Exception ignored) {
        }

        if (rawLrc.isEmpty()) {
            try {
                String uin = extractUin(parseCookieMap(cookie));
                String url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
                        + "?songmid=" + URLEncoder.encode(song.mid, "UTF-8")
                        + "&songtype=0&format=json&nobase64=1&g_tk=5381"
                        + "&loginUin=" + (uin.isEmpty() ? "0" : uin)
                        + "&hostUin=0&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0";
                HttpResponse resp = httpGet(url, "https://y.qq.com/", cookie, true, 7000);
                JSONObject json = safeJson(resp.text());
                rawLrc = decodeQqLyricText(json.optString("lyric", ""));
            } catch (Exception ignored) {
            }
        }

        return MusicModels.parseLrc(rawLrc);
    }

    // ==================== 内部歌单拉取实现 ====================

    private List<MusicModels.SongItem> fetchLikedPlaylistSongs(String cookie) {
        List<MusicModels.SongItem> songs = fetchDirSongs("201", cookie);
        if (!songs.isEmpty()) {
            return songs;
        }
        Map<String, String> cmap = parseCookieMap(cookie);
        String uin = extractUin(cmap);
        if (uin.isEmpty()) {
            return songs;
        }
        try {
            int gtk = MusicModels.getGtk(extractMusicKey(cmap));
            String url = "https://c.y.qq.com/splcloud/fcgi-bin/fcg_musiclist_getmyfav.fcg"
                    + "?dirid=201&dirinfo=1&g_tk=" + gtk
                    + "&format=json&loginUin=" + uin + "&hostUin=" + uin;
            HttpResponse resp = httpGet(url, "https://y.qq.com/", cookie, true, 10000);
            JSONObject body = safeJson(resp.text());
            JSONObject mapMid = body.optJSONObject("mapmid");
            if (mapMid != null && mapMid.length() > 0) {
                List<String> mids = new ArrayList<String>();
                java.util.Iterator<String> it = mapMid.keys();
                while (it.hasNext() && mids.size() < 600) {
                    String mid = it.next();
                    if (mid != null && !mid.isEmpty()) {
                        mids.add(mid);
                    }
                }
                return fetchSongDetailsBatch(mids, cookie);
            }
        } catch (Exception ignored) {
        }
        return songs;
    }

    private List<MusicModels.SongItem> fetchDailySongs(String cookie) {
        try {
            JSONObject req0 = new JSONObject();
            req0.put("module", "music.srfDissInfo.aiDissInfo");
            req0.put("method", "uniform_get_Dissinfo");
            JSONObject param = new JSONObject();
            param.put("dirid", 202);
            param.put("optype", 3);
            param.put("tag", 1);
            param.put("userinfo", 0);
            param.put("pic_dpi", 300);
            req0.put("param", param);
            JSONObject json = callMusicu("req_0", req0, cookie, null);
            JSONObject data = json.optJSONObject("req_0") != null
                    ? json.optJSONObject("req_0").optJSONObject("data") : null;
            if (data != null) {
                return parseSongArray(data.optJSONArray("songlist"));
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<MusicModels.SongItem>();
    }

    private List<MusicModels.SongItem> fetchDirSongs(String dirId, String cookie) {
        String uin = extractUin(parseCookieMap(cookie));
        if (uin.isEmpty()) {
            return new ArrayList<MusicModels.SongItem>();
        }
        List<MusicModels.SongItem> out = new ArrayList<MusicModels.SongItem>();
        int begin = 0;
        int pageSize = 100;
        for (int guard = 0; guard < 300; guard++) {
            try {
                JSONObject req0 = new JSONObject();
                req0.put("module", "music.musicasset.PlaylistFavRead");
                req0.put("method", "GetSongList");
                JSONObject param = new JSONObject();
                param.put("dirId", Long.parseLong(dirId));
                try {
                    param.put("uin", Long.parseLong(uin));
                } catch (Exception e) {
                    param.put("uin", uin);
                }
                param.put("order", 1);
                param.put("begin", begin);
                param.put("num", pageSize);
                req0.put("param", param);
                JSONObject json = callMusicu("req_0", req0, cookie, null);
                JSONObject data = json.optJSONObject("req_0") != null
                        ? json.optJSONObject("req_0").optJSONObject("data") : null;
                if (data == null) {
                    break;
                }
                List<MusicModels.SongItem> page = parseSongArray(firstArray(data, "songlist", "songList", "list"));
                out.addAll(page);
                int total = data.optInt("total", data.optInt("songnum", data.optInt("songNum", -1)));
                if (page.isEmpty()) {
                    break;
                }
                begin += page.size();
                if (total > 0 && out.size() >= total) {
                    break;
                }
            } catch (Exception e) {
                break;
            }
        }
        Log.i("LX04Music", "dir " + dirId + " songs=" + out.size());
        return out;
    }

    private List<MusicModels.SongItem> fetchUniformDissSongs(final String disstid, final String cookie, int expected) {
        final int pageSize = 100;
        final List<MusicModels.SongItem> out = new ArrayList<MusicModels.SongItem>();
        if (expected <= 0) {
            int begin = 0;
            for (int guard = 0; guard < 60; guard++) {
                List<MusicModels.SongItem> page = fetchUniformDissPage(disstid, cookie, begin, pageSize);
                if (page.isEmpty()) {
                    break;
                }
                out.addAll(page);
                begin += page.size();
            }
            Log.i("LX04Music", "diss " + disstid + " songs=" + out.size() + " (serial)");
            return out;
        }
        int pages = (expected + pageSize - 1) / pageSize + 1;
        if (pages > 60) {
            pages = 60;
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<MusicModels.SongItem>>> futures =
                    new ArrayList<Future<List<MusicModels.SongItem>>>(pages);
            for (int i = 0; i < pages; i++) {
                final int begin = i * pageSize;
                futures.add(pool.submit(new Callable<List<MusicModels.SongItem>>() {
                    @Override
                    public List<MusicModels.SongItem> call() {
                        return fetchUniformDissPage(disstid, cookie, begin, pageSize);
                    }
                }));
            }
            int emptyStreak = 0;
            for (Future<List<MusicModels.SongItem>> f : futures) {
                List<MusicModels.SongItem> page;
                try {
                    page = f.get(25, TimeUnit.SECONDS);
                } catch (Exception e) {
                    break;
                }
                if (page.isEmpty()) {
                    if (++emptyStreak >= 2) {
                        break;
                    }
                    continue;
                }
                emptyStreak = 0;
                out.addAll(page);
            }
        } finally {
            pool.shutdownNow();
        }
        Log.i("LX04Music", "diss " + disstid + " songs=" + out.size() + " expect=" + expected);
        return out;
    }

    private List<MusicModels.SongItem> fetchUniformDissPage(String disstid, String cookie, int begin, int pageSize) {
        try {
            JSONObject req1 = new JSONObject();
            req1.put("module", "music.srfDissInfo.aiDissInfo");
            req1.put("method", "uniform_get_Dissinfo");
            JSONObject param = new JSONObject();
            try {
                param.put("disstid", Long.parseLong(disstid));
            } catch (Exception e) {
                param.put("disstid", disstid);
            }
            param.put("userinfo", 1);
            param.put("tag", 1);
            param.put("orderlist", 1);
            param.put("song_begin", begin);
            param.put("song_num", pageSize);
            param.put("onlysonglist", 0);
            param.put("enc_host_uin", "");
            req1.put("param", param);

            JSONObject extraComm = new JSONObject();
            extraComm.put("cv", 4747474);
            extraComm.put("needNewCode", 1);

            JSONObject json = callMusicu("req_1", req1, cookie, extraComm);
            JSONObject data = json.optJSONObject("req_1") != null
                    ? json.optJSONObject("req_1").optJSONObject("data") : null;
            if (data == null) {
                return new ArrayList<MusicModels.SongItem>();
            }
            return parseSongArray(data.optJSONArray("songlist"));
        } catch (Exception e) {
            return new ArrayList<MusicModels.SongItem>();
        }
    }

    private List<MusicModels.SongItem> fetchUccDissSongs(String disstid, String cookie) {
        List<MusicModels.SongItem> out = new ArrayList<MusicModels.SongItem>();
        int begin = 0;
        int pageSize = 100;
        for (int guard = 0; guard < 300; guard++) {
            try {
                Map<String, String> cmap = parseCookieMap(cookie);
                String uin = extractUin(cmap);
                int gtk = MusicModels.getGtk(extractMusicKey(cmap));
                String url = "https://c.y.qq.com/qzone/fcgi-bin/fcg_ucc_getcdinfo_byids_cp.fcg"
                        + "?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid=" + URLEncoder.encode(disstid, "UTF-8")
                        + "&song_begin=" + begin + "&song_num=" + pageSize
                        + "&format=json&g_tk=" + gtk + "&loginUin=" + (uin.isEmpty() ? "0" : uin)
                        + "&hostUin=0&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0";
                HttpResponse resp = httpGet(url, "https://y.qq.com/", cookie, true, 10000);
                JSONObject body = safeJson(resp.text());
                JSONArray cdlist = body.optJSONArray("cdlist");
                if (cdlist == null || cdlist.length() == 0) {
                    break;
                }
                JSONObject cd = cdlist.optJSONObject(0);
                if (cd == null) {
                    break;
                }
                List<MusicModels.SongItem> page = parseSongArray(cd.optJSONArray("songlist"));
                out.addAll(page);
                int total = cd.optInt("songnum", cd.optInt("total_song_num", cd.optInt("song_num", -1)));
                if (page.isEmpty()) {
                    break;
                }
                begin += page.size();
                if (total > 0 && out.size() >= total) {
                    break;
                }
            } catch (Exception e) {
                break;
            }
        }
        Log.i("LX04Music", "ucc " + disstid + " songs=" + out.size());
        return out;
    }

    private List<MusicModels.SongItem> fetchSongDetailsBatch(List<String> mids, String cookie) {
        List<MusicModels.SongItem> out = new ArrayList<MusicModels.SongItem>();
        for (int start = 0; start < mids.size(); start += 30) {
            int end = Math.min(mids.size(), start + 30);
            StringBuilder joined = new StringBuilder();
            for (int i = start; i < end; i++) {
                if (i > start) {
                    joined.append(',');
                }
                joined.append(mids.get(i));
            }
            try {
                JSONObject songinfo = new JSONObject();
                songinfo.put("module", "music.pf_song_detail_svr");
                songinfo.put("method", "get_song_detail_yqq");
                JSONObject param = new JSONObject();
                param.put("song_mid", joined.toString());
                songinfo.put("param", param);

                JSONObject json = callMusicu("songinfo", songinfo, cookie, null);
                JSONObject data = json.optJSONObject("songinfo") != null
                        ? json.optJSONObject("songinfo").optJSONObject("data") : null;
                if (data != null) {
                    JSONArray arr = data.optJSONArray("track_info");
                    if (arr != null) {
                        out.addAll(parseSongArray(arr));
                    } else if (data.optJSONObject("track_info") != null) {
                        MusicModels.SongItem item = mapTrack(data.optJSONObject("track_info"));
                        if (item != null) {
                            out.add(item);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private void appendPlaylistsFromArray(
            JSONArray arr,
            boolean subscribed,
            Set<String> seenKeys,
            List<MusicModels.PlaylistItem> out) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject pl = arr.optJSONObject(i);
            if (pl == null) {
                continue;
            }
            String dirid = optAnyString(pl, "dirid", "dirId", "dir_id");
            String tid = optAnyString(pl, "tid", "dissid", "diss_id", "dissId", "playlist_id", "playlistId");
            String id = !tid.isEmpty() ? tid : (!dirid.isEmpty() ? dirid : optAnyString(pl, "id"));
            if (id.isEmpty() || ("0".equals(id) && !"201".equals(dirid))) {
                continue;
            }
            String name = MusicModels.decodeHtmlEntities(optAnyString(
                    pl, "dirName", "dirname", "dir_name", "DissName", "dissname", "diss_name", "Title", "title", "name"));
            if ("201".equals(dirid) || "201".equals(id) || "我喜欢".equals(name)) {
                continue;
            }
            String key = "id:" + id;
            if (!seenKeys.add(key)) {
                continue;
            }
            String cover = optAnyString(pl, "diss_cover", "logo", "picurl", "picUrl", "pic_url", "bigpicUrl", "cover", "pic");
            int cnt = Math.max(pl.optInt("songNum", 0), Math.max(pl.optInt("songnum", 0), pl.optInt("song_cnt", 0)));
            out.add(new MusicModels.PlaylistItem(id, dirid, name.isEmpty() ? "未命名歌单" : name, cover, cnt, subscribed, "user"));
        }
    }

    private List<MusicModels.SongItem> parseSongArray(JSONArray arr) {
        List<MusicModels.SongItem> out = new ArrayList<MusicModels.SongItem>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length() && out.size() < 120; i++) {
            JSONObject raw = arr.optJSONObject(i);
            if (raw == null) {
                continue;
            }
            JSONObject track = firstObject(raw, "track_info", "songInfo", "songinfo", "song");
            MusicModels.SongItem item = mapTrack(track != null ? track : raw);
            if (item != null) {
                out.add(item);
            }
        }
        return out;
    }

    private static MusicModels.SongItem mapTrack(JSONObject t) {
        if (t == null) {
            return null;
        }
        String mid = optAnyString(t, "mid", "songmid", "songMid");
        String id = optAnyString(t, "id", "songid", "songId", "songID");
        if (mid.isEmpty() && id.isEmpty()) {
            return null;
        }
        String name = MusicModels.decodeHtmlEntities(optAnyString(t, "name", "title", "songname", "songName"));
        if (name.isEmpty()) {
            return null;
        }

        // 歌手
        StringBuilder artistSb = new StringBuilder();
        JSONArray singers = firstArray(t, "singer", "singerInfo");
        if (singers != null) {
            for (int i = 0; i < singers.length(); i++) {
                JSONObject s = singers.optJSONObject(i);
                if (s == null) {
                    continue;
                }
                String sName = MusicModels.decodeHtmlEntities(optAnyString(s, "name", "title"));
                if (!sName.isEmpty()) {
                    if (artistSb.length() > 0) {
                        artistSb.append(" / ");
                    }
                    artistSb.append(sName);
                }
            }
        }
        String artist = artistSb.length() > 0
                ? artistSb.toString()
                : MusicModels.decodeHtmlEntities(optAnyString(t, "singername", "singer"));

        // 专辑
        JSONObject albObj = t.optJSONObject("album");
        String albumMid = albObj != null ? optAnyString(albObj, "mid", "pmid") : "";
        if (albumMid.isEmpty()) {
            albumMid = optAnyString(t, "albummid", "albumMid");
        }
        String albumName = albObj != null ? optAnyString(albObj, "name", "title") : "";
        if (albumName.isEmpty()) {
            albumName = optAnyString(t, "albumname", "albumName");
        }
        albumName = MusicModels.decodeHtmlEntities(albumName);

        // mediaMid
        JSONObject fileObj = t.optJSONObject("file");
        String mediaMid = fileObj != null ? optAnyString(fileObj, "media_mid") : "";
        if (mediaMid.isEmpty()) {
            mediaMid = optAnyString(t, "strMediaMid", "media_mid", "mediaMid");
        }

        // 时长（秒）
        int interval = t.optInt("interval", t.optInt("songInterval", t.optInt("duration", 0)));
        if (interval > 10000) {
            interval /= 1000;
        }

        // VIP 判断：pay_play=1 且非限免才需付费播放（pay_month=1 仅代表绿钻下载限制，多数仍可免费在线播）
        boolean vipOnly = false;
        JSONObject payObj = t.optJSONObject("pay");
        if (payObj != null) {
            int timeFree = payObj.optInt("time_free", 0);
            int payPlay = payObj.optInt("pay_play", payObj.optInt("payplay", 0));
            vipOnly = (timeFree != 1) && (payPlay == 1);
        }

        String rawCover = optAnyString(t, "albumimg", "albumImg", "albumpic", "albumPic", "pic");
        return new MusicModels.SongItem(
                id, mid, mediaMid, name, artist, albumName, albumMid, interval, vipOnly, rawCover
        );
    }

    // ==================== 4. 通用 musicu & HTTP/Cookie 助手 ====================

    private JSONObject callMusicu(String blockKey, JSONObject reqBlock, String cookieHeader, JSONObject extraComm) throws Exception {
        JSONObject payload = new JSONObject();
        Map<String, String> cmap = parseCookieMap(cookieHeader);
        String uin = extractUin(cmap);
        if (uin.isEmpty()) {
            uin = "0";
        }
        String musicKey = extractMusicKey(cmap);

        JSONObject comm = new JSONObject();
        comm.put("uin", uin);
        comm.put("format", "json");
        comm.put("ct", !musicKey.isEmpty() ? 19 : 24);
        comm.put("cv", 0);
        comm.put("platform", "yqq.json");
        if (!musicKey.isEmpty()) {
            comm.put("authst", musicKey);
        }
        String tmeType = cmap.get("tmeLoginType");
        if (tmeType != null && !tmeType.isEmpty()) {
            try {
                int lt = Integer.parseInt(tmeType);
                if (lt > 0) {
                    comm.put("tmeLoginType", lt);
                }
            } catch (Exception ignored) {
            }
        }
        if (extraComm != null) {
            java.util.Iterator<String> keys = extraComm.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                comm.put(k, extraComm.get(k));
            }
        }
        payload.put("comm", comm);
        payload.put(blockKey, reqBlock);

        HttpResponse resp = httpPost(
                MUSICU_URL,
                "https://y.qq.com/",
                "https://y.qq.com",
                "application/json;charset=UTF-8",
                cookieHeader,
                payload.toString(),
                true,
                10000
        );
        return safeJson(resp.text());
    }

    private static String decodeQqLyricText(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        String trimmed = raw.trim();
        if (!trimmed.contains("[") && BASE64_LIKELY_PATTERN.matcher(trimmed).matches()) {
            try {
                byte[] decoded = Base64.decode(trimmed, Base64.DEFAULT);
                String text = new String(decoded, StandardCharsets.UTF_8);
                if (text.contains("[")) {
                    trimmed = text;
                }
            } catch (Exception ignored) {
            }
        }
        return MusicModels.decodeHtmlEntities(trimmed);
    }

    private static boolean isAuthRejectedCode(int code) {
        return code == 1000 || code == 100001 || code == -100 || code == -1000 || code == 40001;
    }

    private static Map<String, String> parseCookieMap(String cookieHeader) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (cookieHeader == null || cookieHeader.trim().isEmpty()) {
            return map;
        }
        String[] parts = cookieHeader.split(";");
        for (String p : parts) {
            String trimmed = p.trim();
            int eq = trimmed.indexOf('=');
            if (eq > 0 && eq < trimmed.length() - 1) {
                map.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
            }
        }
        return map;
    }

    private static void mergeCookies(Map<String, String> target, List<String> setCookieValues) {
        if (setCookieValues == null) {
            return;
        }
        for (String raw : setCookieValues) {
            if (raw == null) {
                continue;
            }
            String first = raw.split(";")[0].trim();
            int eq = first.indexOf('=');
            if (eq > 0 && eq < first.length() - 1) {
                target.put(first.substring(0, eq).trim(), first.substring(eq + 1).trim());
            }
        }
    }

    private static String cookieMapToHeader(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static String extractMusicKey(Map<String, String> map) {
        String k = map.get("qm_keyst");
        if (k != null && !k.isEmpty()) {
            return k;
        }
        k = map.get("qqmusic_key");
        return k == null ? "" : k;
    }

    private static String extractUin(Map<String, String> map) {
        String loginType = map.get("login_type");
        if ("2".equals(loginType)) {
            String wx = normalizeDigits(map.get("wxuin"));
            if (!wx.isEmpty()) {
                return wx;
            }
        }
        String[] keys = new String[]{"uin", "p_uin", "qqmusic_uin", "str_musicid"};
        for (String key : keys) {
            String d = normalizeDigits(map.get(key));
            if (!d.isEmpty()) {
                return d;
            }
        }
        return "";
    }

    private static String normalizeDigits(String val) {
        if (val == null) {
            return "";
        }
        String digits = val.replaceAll("\\D", "").replaceFirst("^0+", "");
        return digits;
    }

    private static JSONObject safeJson(String text) {
        if (text == null) {
            return new JSONObject();
        }
        String raw = text.trim();
        if (raw.startsWith("callback(") && raw.endsWith(")")) {
            raw = raw.substring(9, raw.length() - 1).trim();
        } else if (raw.startsWith("callback(") && raw.endsWith(");")) {
            raw = raw.substring(9, raw.length() - 2).trim();
        }
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String optAnyString(JSONObject obj, String... keys) {
        for (String k : keys) {
            if (!obj.has(k) || obj.isNull(k)) {
                continue;
            }
            String v = String.valueOf(obj.opt(k)).trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                return v;
            }
        }
        return "";
    }

    private static JSONArray firstArray(JSONObject obj, String... keys) {
        for (String k : keys) {
            JSONArray a = obj.optJSONArray(k);
            if (a != null && a.length() > 0) {
                return a;
            }
        }
        return null;
    }

    private static JSONObject firstObject(JSONObject obj, String... keys) {
        for (String k : keys) {
            JSONObject o = obj.optJSONObject(k);
            if (o != null) {
                return o;
            }
        }
        return null;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String resolveUrl(String baseUrl, String relative) {
        try {
            return new URL(new URL(baseUrl), relative).toString();
        } catch (Exception e) {
            return relative;
        }
    }

    private static final class HttpResponse {
        final int status;
        final String location;
        final List<String> setCookies;
        final byte[] body;

        HttpResponse(int status, String location, List<String> setCookies, byte[] body) {
            this.status = status;
            this.location = location == null ? "" : location;
            this.setCookies = setCookies;
            this.body = body;
        }

        String text() {
            return body == null ? "" : new String(body, StandardCharsets.UTF_8);
        }
    }

    private static HttpResponse httpGet(
            String urlStr,
            String referer,
            String cookie,
            boolean followRedirects,
            int timeoutMs) throws Exception {
        return executeHttp("GET", urlStr, referer, "", "", cookie, null, followRedirects, timeoutMs);
    }

    private static HttpResponse httpPost(
            String urlStr,
            String referer,
            String origin,
            String contentType,
            String cookie,
            String bodyStr,
            boolean followRedirects,
            int timeoutMs) throws Exception {
        return executeHttp("POST", urlStr, referer, origin, contentType, cookie, bodyStr, followRedirects, timeoutMs);
    }

    private static HttpResponse executeHttp(
            String method,
            String urlStr,
            String referer,
            String origin,
            String contentType,
            String cookie,
            String bodyStr,
            boolean followRedirects,
            int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(followRedirects);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", UA);
            if (referer != null && !referer.isEmpty()) {
                conn.setRequestProperty("Referer", referer);
            }
            if (origin != null && !origin.isEmpty()) {
                conn.setRequestProperty("Origin", origin);
            }
            if (cookie != null && !cookie.isEmpty()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            if ("POST".equals(method) && bodyStr != null) {
                conn.setDoOutput(true);
                if (contentType != null && !contentType.isEmpty()) {
                    conn.setRequestProperty("Content-Type", contentType);
                }
                byte[] out = bodyStr.getBytes(StandardCharsets.UTF_8);
                OutputStream os = conn.getOutputStream();
                os.write(out);
                os.flush();
                os.close();
            }

            int status = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            List<String> setCookies = new ArrayList<String>();
            Map<String, List<String>> headers = conn.getHeaderFields();
            if (headers != null) {
                for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                    if (entry.getKey() != null && "set-cookie".equalsIgnoreCase(entry.getKey()) && entry.getValue() != null) {
                        setCookies.addAll(entry.getValue());
                    }
                }
            }

            InputStream is = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
            byte[] bytes = new byte[0];
            if (is != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > 2 * 1024 * 1024) {
                        break;
                    }
                    bos.write(buf, 0, n);
                }
                bytes = bos.toByteArray();
                is.close();
            }
            return new HttpResponse(status, location, setCookies, bytes);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}


