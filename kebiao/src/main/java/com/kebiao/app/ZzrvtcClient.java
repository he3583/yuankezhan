package com.kebiao.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 郑州铁路职业技术学院 课表客户端（原生 Android，直连，无外部后端）
 *
 * 这所学校的入口和陕西能源完全不同，链路是：
 *
 *   1) sec.zzrvtc.edu.cn  木云科技「资源访问控制系统」(webvpn 应用安全网关)
 *      /rump_frontend/redirectToCas/  会吐一个 <a href>，里面是 webvpn 代理过的 CAS 登录页
 *   2) CAS 统一身份认证（学号 + 密码，明文，无验证码）
 *      POST 之后 302 到 /rump_frontend/loginFromCas/?ticket=... ，
 *      这一跳才会下发 my_vpn_ticket + my_client_ticket，少了它 webvpn 一律跳回登录页
 *   3) 教务是青果 KINGOSOFT v9，域名 xjwgl.zzrvtc.edu.cn，
 *      经 webvpn 用 /webvpn/<ent('https')>/<ent(host)>/<path> 访问
 *      ent() = 逐字节 + md5("sec.zzrvtc.edu.cn:443") 对应字节，再 base64 + url-safe 替换
 *   4) 课表页 frame/desk/showLessonSchedule4User.action 只是查询表单，
 *      数据要 POST frame/desk/showLessonScheduleDetail.action（weeks 空 = 整学期）
 *
 * 注意：绝对不要走 /rump_frontend/login/（那是网关自己的 sys 账户登录，学号密码进不去，
 * 会一直返回「用户名或密码错误」）；也不要直接点「教务系统」应用，走的是另一条门户链路。
 */
public class ZzrvtcClient {

    private static final String BASE = "https://sec.zzrvtc.edu.cn";
    private static final String XJ_HOST = "xjwgl.zzrvtc.edu.cn";
    public static final String SCHOOL = "郑州铁路职业技术学院";

    private static final Charset UTF8 = StandardCharsets.UTF_8;
    private static final Charset GBK = Charset.forName("GBK");

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";

    /** webvpn 的 URL 加密密钥：md5("host:443")，host 就是网关自己的域名 */
    private static final String ENT_KEY = md5Hex("sec.zzrvtc.edu.cn:443");

    private final Map<String, String> cookies = new LinkedHashMap<>();

    /* ══════════════════════════════════════
       HTTP 基础
       ══════════════════════════════════════ */

    private static class Resp {
        int status;
        String text = "";
        String url = "";
        String location = "";
    }

    /** 网关/教务拒绝：多半是登录态丢了，需要重新走一遍 CAS */
    public static class SessionExpired extends Exception {
        public SessionExpired(String msg) {
            super(msg);
        }
    }

    /** 单跳请求（不跟随重定向） */
    private Resp once(String url, String method, Map<String, String> form, String referer)
            throws Exception {
        long t0 = System.currentTimeMillis();
        String body = form == null ? "" : encodeForm(form);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(45000);
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        conn.setRequestProperty("Connection", "close");
        // webvpn 网关的 gzip 流经常在结尾被截断，OkHttp 解压时会抛
        // EOFException: source exhausted prematurely，直接要求明文最稳
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (referer != null) conn.setRequestProperty("Referer", referer);
        String ck = cookieHeader();
        if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);

        if (form != null) {
            byte[] bytes = body.getBytes(UTF8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8");
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }

        Resp r = new Resp();
        r.url = url;
        try {
            r.status = conn.getResponseCode();
            r.location = conn.getHeaderField("Location");
            collectCookies(conn);
            if (r.status >= 300 && r.status < 400) {
                // 重定向的 body 没用，不读；读空 body 反而会踩 gzip 解压异常
                r.text = "";
            } else {
                InputStream is = (r.status >= 400) ? conn.getErrorStream() : conn.getInputStream();
                r.text = decodeSmart(maybeGunzip(readAllSafe(is)));
            }
        } finally {
            conn.disconnect();
            try {
                // 抓包上报（密码字段脱敏），方便用户反馈问题时定位
                String safe = body.replaceAll("password=[^&]*", "password=***");
                Capture.net(method, url, safe, r.status,
                        System.currentTimeMillis() - t0, r.text);
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    /** 跟随重定向（最多 8 跳）；POST 遇 30x 按浏览器行为降级成 GET */
    private Resp follow(String url, String method, Map<String, String> form, String referer)
            throws Exception {
        String cur = url;
        String m = method;
        Map<String, String> f = form;
        String ref = referer;
        Resp r = null;
        for (int hop = 0; hop < 8; hop++) {
            try {
                r = once(cur, m, f, ref);
            } catch (java.io.IOException ioe) {
                // 网络抖动重试一次，再失败才往上抛
                r = once(cur, m, f, ref);
            }
            if (r.status < 300 || r.status >= 400 || r.location == null || r.location.isEmpty()) {
                return r;
            }
            cur = resolve(cur, r.location);
            ref = r.url;
            m = "GET";
            f = null;
        }
        return r == null ? new Resp() : r;
    }

    private static String resolve(String base, String loc) {
        if (loc.startsWith("http://") || loc.startsWith("https://")) return loc;
        try {
            URL u = new URL(base);
            if (loc.startsWith("/")) {
                return u.getProtocol() + "://" + u.getHost()
                        + (u.getPort() > 0 && u.getPort() != 443 && u.getPort() != 80
                        ? ":" + u.getPort() : "") + loc;
            }
            String dir = base.substring(0, base.lastIndexOf('/') + 1);
            return dir + loc;
        } catch (Exception e) {
            return loc;
        }
    }

    private void collectCookies(HttpURLConnection conn) {
        Map<String, List<String>> hs = conn.getHeaderFields();
        if (hs == null) return;
        for (Map.Entry<String, List<String>> e : hs.entrySet()) {
            if (e.getKey() == null || !e.getKey().equalsIgnoreCase("Set-Cookie")) continue;
            for (String raw : e.getValue()) {
                if (raw == null) continue;
                int eq = raw.indexOf('=');
                if (eq <= 0) continue;
                String name = raw.substring(0, eq).trim();
                String val = raw.substring(eq + 1);
                int sc = val.indexOf(';');
                if (sc >= 0) val = val.substring(0, sc);
                if (name.isEmpty()) continue;
                cookies.put(name, val.trim());
            }
        }
    }

    private String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static String encodeForm(Map<String, String> form) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
        }
        return sb.toString();
    }

    private static byte[] readAll(InputStream is) throws Exception {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toByteArray();
    }

    /**
     * 同 readAll，但读流出错时保留已读部分不抛异常。
     * webvpn 网关偶尔把 gzip 流截断，OkHttp 会抛
     * EOFException: source exhausted prematurely，这里兜住，能解析多少算多少。
     */
    private static byte[] readAllSafe(InputStream is) {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        } catch (Throwable ignored) {
        }
        try {
            is.close();
        } catch (Throwable ignored) {
        }
        return bos.toByteArray();
    }

    /**
     * 兜底：万一服务器无视 identity 还是塞了 gzip（OkHttp 就不会自动解压），
     * 这里按 gzip 魔数识别后手动解开；解不开就原样返回。
     */
    private static byte[] maybeGunzip(byte[] data) {
        if (data == null || data.length < 2) return data;
        if ((data[0] & 0xff) != 0x1f || (data[1] & 0xff) != 0x8b) return data;
        try {
            java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(
                    new java.io.ByteArrayInputStream(data));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = gz.read(buf)) > 0) bo.write(buf, 0, n);
            gz.close();
            return bo.toByteArray();
        } catch (Throwable t) {
            return data;
        }
    }

    /** 青果页面 UTF-8 / GBK 混着来：先严格试 UTF-8，失败再 GBK */
    private static String decodeSmart(byte[] data) {
        if (data == null || data.length == 0) return "";
        try {
            java.nio.charset.CharsetDecoder dec = UTF8.newDecoder();
            dec.onMalformedInput(java.nio.charset.CodingErrorAction.REPORT);
            dec.onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return dec.decode(java.nio.ByteBuffer.wrap(data)).toString();
        } catch (Exception e) {
            return new String(data, GBK);
        }
    }

    /* ══════════════════════════════════════
       webvpn URL 编码
       ══════════════════════════════════════ */

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(UTF8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 网关前端 ent() 的等价实现：
     * 明文字节逐个加上 key 对应字节（模 256），拼成 ".a.b.c" 再 base64，最后 + → - 、/ → _
     */
    static String ent(String plain) {
        byte[] kb = ENT_KEY.getBytes(UTF8);
        if (kb.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < plain.length(); i++) {
            int v = ((plain.charAt(i) & 255) + (kb[i % kb.length] & 255)) & 255;
            sb.append('.').append(v);
        }
        String b64 = android.util.Base64.encodeToString(
                sb.toString().getBytes(UTF8), android.util.Base64.NO_WRAP);
        return b64.replace('+', '-').replace('/', '_');
    }

    private static String wv(String host, String path) {
        return BASE + "/webvpn/" + ent("https") + "/" + ent(host) + "/" + path;
    }

    /* ══════════════════════════════════════
       登录 + 抓课表
       ══════════════════════════════════════ */

    private static String pick(String text, String regex) {
        if (text == null) return null;
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** 走一遍统一身份认证，拿到 webvpn 的两张票 */
    private void casLogin(String sid, String pwd) throws Exception {
        cookies.clear();

        Resp r = follow(BASE + "/rump_frontend/redirectToCas/", "GET", null, null);
        String loginUrl = pick(r.text, "href=\"(https://[^\"]*?/login\\?service=[^\"]+)\"");
        if (loginUrl == null) {
            throw new Exception("统一认证入口异常，请稍后重试（网关没有返回跳转地址）");
        }
        loginUrl = loginUrl.replace("&amp;", "&");

        r = follow(loginUrl, "GET", null, null);
        String lt = pick(r.text, "name=\"lt\" value=\"([^\"]*)\"");
        String exe = pick(r.text, "name=\"execution\" value=\"([^\"]*)\"");
        String action = pick(r.text, "<form id=\"fm1\"[^>]*action=\"([^\"]*)\"");
        if (action == null) {
            throw new Exception("统一认证页面异常，请稍后重试");
        }
        action = action.replace("&amp;", "&");
        String postUrl = action.startsWith("http") ? action
                : (action.startsWith("/") ? BASE + action : BASE + "/" + action);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("username", sid);
        form.put("password", pwd);
        form.put("lt", lt == null ? "" : lt);
        form.put("execution", exe == null ? "" : exe);
        form.put("_eventId", "submit");

        // 这一跳必须跟随到底：只有 302 到 loginFromCas?ticket=... 才会下发 client ticket
        r = follow(postUrl, "POST", form, loginUrl);

        if (!cookies.containsKey("my_client_ticket")) {
            String t = r.text == null ? "" : r.text;
            if (t.contains("密码错误") || t.contains("账号或密码") || t.contains("用户名或密码")
                    || t.contains("认证失败")) {
                throw new Exception("学号或密码不正确");
            }
            if (t.contains("锁定") || t.contains("停用")) {
                throw new Exception("账号已被锁定，请先在学校统一认证平台处理");
            }
            throw new Exception("统一身份认证未通过，请检查学号密码或稍后重试");
        }
    }

    /**
     * 登录并抓整学期课表
     *
     * @return {student:{name,sid,school}, courses:[{name,teacher,room,day,p1,p2,weeks[]}], term, src}
     */
    public JSONObject loginAndFetch(String sid, String pwd) throws Exception {
        casLogin(sid, pwd);

        // 进青果（CAS SSO），失败说明网关票没生效
        Resp r = follow(wv(XJ_HOST, "zztljw/caslogin"), "GET", null, null);
        if (r.text != null && r.text.contains("rump_frontend/login")) {
            throw new SessionExpired("登录态已失效，请重新登录");
        }

        // 课表查询页：只为了拿当前学年学期
        String formUrl = wv(XJ_HOST, "zztljw/frame/desk/showLessonSchedule4User.action");
        r = follow(formUrl, "GET", null, null);
        if (r.text == null || !r.text.contains("教学安排表")) {
            throw new Exception("教务系统入口异常，请稍后重试");
        }
        String xn = pick(r.text, "var\\s+dqxn\\s*=\\s*\"(\\d+)\"");
        String xq = pick(r.text, "var\\s+dqxq\\s*=\\s*\"(\\d+)\"");
        if (xn == null) xn = "2026";
        if (xq == null) xq = "0";

        // 真正的课表数据：weeks 留空 = 整学期
        Map<String, String> form = new LinkedHashMap<>();
        form.put("weeks", "");
        form.put("xnxq", xn + "-" + xq);
        r = follow(wv(XJ_HOST, "zztljw/frame/desk/showLessonScheduleDetail.action"),
                "POST", form, formUrl);

        if (r.text == null || !r.text.contains("kbDiv")) {
            throw new Exception("课表页面异常（HTTP " + r.status + "），请稍后重试");
        }

        JSONArray courses = parseCourses(r.text);
        if (courses.length() == 0) {
            throw new Exception("教务系统没有返回课程，可能本学期课表还没发布");
        }

        JSONObject stu = new JSONObject();
        stu.put("name", "");
        stu.put("sid", sid == null ? "" : sid);
        stu.put("school", SCHOOL);

        JSONObject out = new JSONObject();
        out.put("kb", 1);
        out.put("student", stu);
        out.put("courses", courses);
        String term = pick(r.text, ">\\s*(\\d{4}-\\d{4}学年第.学期教学安排表)\\s*<");
        out.put("term", term == null ? "" : term.replace("教学安排表", ""));
        out.put("src", "zz");
        out.put("xq", xn + "-" + xq);

        // 教学周锚点：郑州铁大和陕西能源开学周不同，写进去让前端按这个算第几周
        int cw = currentWeek();
        if (cw > 0) {
            out.put("anchorWeek", cw);
            out.put("anchorMonday", mondayOf(new java.util.Date()));
        }
        return out;
    }

    /**
     * 当前教学周：iapp 的公网接口，不需要登录（POST currentTime=yyyy-MM-dd）
     * 拿不到就返回 0，前端退回默认锚点，不影响课表本身
     */
    private int currentWeek() {
        try {
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.CHINA).format(new java.util.Date());
            Map<String, String> f = new LinkedHashMap<>();
            f.put("currentTime", today);
            String t = plainPost(
                    "https://iapp.zzrvtc.edu.cn/microapplication/api/course/getWeekDayByCurrentTime", f);
            String v = pick(t, "\"obj\"\\s*:\\s*\"(\\d+)\"");
            return v == null ? 0 : Integer.parseInt(v);
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 本周一（yyyy-MM-dd） */
    private static String mondayOf(java.util.Date d) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTime(d);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        int dow = c.get(java.util.Calendar.DAY_OF_WEEK);
        int back = (dow == java.util.Calendar.SUNDAY) ? 6 : dow - 2;
        c.add(java.util.Calendar.DAY_OF_MONTH, -back);
        return new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.CHINA).format(c.getTime());
    }

    /** 不携带网关 cookie 的独立 POST（给公网接口用） */
    private static String plainPost(String url, Map<String, String> form) {
        HttpURLConnection c = null;
        try {
            byte[] b = encodeForm(form).getBytes(UTF8);
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(b);
            }
            InputStream is = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            return decodeSmart(maybeGunzip(readAllSafe(is)));
        } catch (Throwable t) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ══════════════════════════════════════
       课表 HTML 解析
       ══════════════════════════════════════ */

    /** 一个单元格：可能是一格多门课（<ul><li> 或 <br> 分隔） */
    private static class Cell {
        boolean multi;
        String text = "";
        List<String> items = new ArrayList<>();
    }

    private static JSONArray parseCourses(String html) throws Exception {
        int a = html.indexOf("<table");
        int b = html.lastIndexOf("</table>");
        if (a < 0 || b <= a) throw new Exception("课表页面结构异常");
        String tbl = html.substring(a, b);

        Matcher mr = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL).matcher(tbl);
        // day|sec|原文 → 先收集原始条目
        List<int[]> where = new ArrayList<>();
        List<String> rawItems = new ArrayList<>();

        while (mr.find()) {
            List<Cell> cs = cellsOf(mr.group(1));
            int secIdx = -1;
            int sec = 0;
            for (int i = 0; i < cs.size(); i++) {
                Cell c = cs.get(i);
                if (!c.multi && c.text.matches("^\\d+\\s*[（(].*")) {
                    secIdx = i;
                    sec = Integer.parseInt(c.text.replaceAll("^(\\d+).*", "$1"));
                    break;
                }
            }
            if (secIdx < 0) continue;
            for (int d = 0; d < 7; d++) {
                int idx = secIdx + 1 + d;
                if (idx >= cs.size()) break;
                Cell c = cs.get(idx);
                if (!c.multi) continue;
                for (String it : c.items) {
                    where.add(new int[]{d + 1, sec});
                    rawItems.add(it);
                }
            }
        }

        // 解析成课程片段
        List<JSONObject> parts = new ArrayList<>();
        List<int[]> partWhere = new ArrayList<>();
        for (int i = 0; i < rawItems.size(); i++) {
            JSONObject c = splitItem(rawItems.get(i), where.get(i)[0], where.get(i)[1]);
            if (c != null) {
                parts.add(c);
                partWhere.add(where.get(i));
            }
        }

        // 同课同时段同教室的多段周次合并（教务会把 1-3,5 和 13-14 拆成两条）
        Map<String, JSONObject> merged = new LinkedHashMap<>();
        for (JSONObject c : parts) {
            String key = c.optString("name") + "|" + c.optString("teacher") + "|"
                    + c.optString("room") + "|" + c.optInt("day") + "|"
                    + c.optInt("p1") + "|" + c.optInt("p2");
            JSONObject exist = merged.get(key);
            if (exist == null) {
                merged.put(key, c);
            } else {
                JSONArray wa = exist.optJSONArray("weeks");
                JSONArray wb = c.optJSONArray("weeks");
                Set<Integer> set = new LinkedHashSet<>();
                if (wa != null) for (int i = 0; i < wa.length(); i++) set.add(wa.optInt(i));
                if (wb != null) for (int i = 0; i < wb.length(); i++) set.add(wb.optInt(i));
                JSONArray all = new JSONArray();
                for (int w : new java.util.TreeSet<>(set)) all.put(w);
                try {
                    exist.put("weeks", all);
                } catch (Exception ignored) {
                }
            }
        }

        // 连堂合并：同一门课、同教室、同周次、节次相连的，合成一节大课（p1..p2）
        // 教务是逐节排的，不合并的话前端会把一门连堂课画成好几个小格
        Map<String, List<JSONObject>> groups = new LinkedHashMap<>();
        for (JSONObject c : merged.values()) {
            String k = c.optString("name") + "|" + c.optString("teacher") + "|"
                    + c.optString("room") + "|" + c.optInt("day") + "|"
                    + c.optString("weeks");
            List<JSONObject> g = groups.get(k);
            if (g == null) {
                g = new ArrayList<>();
                groups.put(k, g);
            }
            g.add(c);
        }

        JSONArray out = new JSONArray();
        for (List<JSONObject> g : groups.values()) {
            Collections.sort(g, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return a.optInt("p1") - b.optInt("p1");
                }
            });
            JSONObject cur = null;
            for (JSONObject c : g) {
                if (cur != null && c.optInt("p1") == cur.optInt("p2") + 1) {
                    try {
                        cur.put("p2", c.optInt("p2"));
                    } catch (Exception ignored) {
                    }
                } else {
                    cur = c;
                    out.put(c);
                }
            }
        }
        return out;
    }

    private static List<Cell> cellsOf(String rowHtml) {
        List<Cell> out = new ArrayList<>();
        Matcher mt = Pattern.compile("<td([^>]*)>(.*?)</td>", Pattern.DOTALL).matcher(rowHtml);
        while (mt.find()) {
            String inner = mt.group(2);
            Cell c = new Cell();
            Matcher mu = Pattern.compile("<ul[^>]*>(.*?)</ul>", Pattern.DOTALL).matcher(inner);
            if (mu.find()) {
                c.multi = true;
                String[] arr = mu.group(1).split("(?i)<br\\s*/?>");
                for (String s : arr) {
                    String v = stripTags(s);
                    if (!v.isEmpty()) c.items.add(v);
                }
            } else {
                c.text = stripTags(inner).replaceAll("\\s+", " ").trim();
            }
            out.add(c);
        }
        return out;
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        return s.replaceAll("<[^>]+>", "").replace("&nbsp;", " ")
                .replace("&ensp;", " ").replace("&amp;", "&").trim();
    }

    /**
     * 单条原始文本 → 课程 JSON
     * 教务格式：「课程名 教师(周次 教室)」，例如
     *   电气控制与PLC应用 刘壮(6-10,12-14,16-18 新8331-328)
     *   俄语口语Ⅱ（外方） BERNOTAS IGOR(6-9 新7543)
     */
    private static JSONObject splitItem(String it, int day, int sec) {
        Matcher m = Pattern.compile("^(.*?)[（(]([^（()）]*)[)）]\\s*$", Pattern.DOTALL).matcher(it);
        if (!m.find()) return null;
        String left = m.group(1).trim();
        String inner = m.group(2).trim();

        // 教师：从尾部往前收纯拉丁字母的词（外教名会是 "BERNOTAS IGOR" 这种多段）
        List<String> toks = new ArrayList<>();
        for (String s : left.split("\\s+")) if (!s.isEmpty()) toks.add(s);
        List<String> teacher = new ArrayList<>();
        while (!toks.isEmpty()) {
            String last = toks.get(toks.size() - 1);
            if (last.matches("^[A-Za-z.\\-']+$") && last.length() <= 20) {
                teacher.add(0, toks.remove(toks.size() - 1));
            } else {
                break;
            }
        }
        if (teacher.isEmpty() && !toks.isEmpty()) teacher.add(toks.remove(toks.size() - 1));
        StringBuilder nb = new StringBuilder();
        for (String s : toks) {
            if (nb.length() > 0) nb.append(' ');
            nb.append(s);
        }
        String name = nb.toString().trim();
        if (name.isEmpty()) return null;

        // 周次 + 教室
        String weeksStr = inner;
        String room = "";
        Matcher mw = Pattern.compile("^([\\d,\\-]+)\\s+(.*)$", Pattern.DOTALL).matcher(inner);
        if (mw.find()) {
            weeksStr = mw.group(1);
            room = mw.group(2).trim();
        } else if (inner.matches("^[\\d,\\-]+$")) {
            weeksStr = inner;
            room = "";
        }

        JSONArray weeks = new JSONArray();
        Set<Integer> set = new java.util.TreeSet<>();
        for (String p : weeksStr.split(",")) {
            p = p.trim();
            if (p.isEmpty()) continue;
            int dash = p.indexOf('-');
            if (dash > 0) {
                try {
                    int s1 = Integer.parseInt(p.substring(0, dash).trim());
                    int s2 = Integer.parseInt(p.substring(dash + 1).trim());
                    if (s2 < s1) {
                        int t = s1;
                        s1 = s2;
                        s2 = t;
                    }
                    for (int i = s1; i <= s2 && i - s1 < 40; i++) set.add(i);
                } catch (Exception ignored) {
                }
            } else {
                try {
                    set.add(Integer.parseInt(p));
                } catch (Exception ignored) {
                }
            }
        }
        for (int w : set) weeks.put(w);

        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("teacher", join(teacher));
            o.put("room", room);
            o.put("day", day);
            o.put("p1", sec);
            o.put("p2", sec);
            o.put("weeks", weeks);
        } catch (Exception e) {
            return null;
        }
        return o;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }
}
