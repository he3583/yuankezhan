package com.kebiao.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;

/**
 * 正方教务系统客户端（原生 Android 实现，无需外部后端）
 */
public class ZfClient {

    private static final String BASE = "http://jwxt.sxny.cn:9110";
    private static final Charset GBK = Charset.forName("GBK");
    private static final Charset UTF8 = StandardCharsets.UTF_8;

    private final Map<String, String> cookies = new HashMap<>();
    private static final SecureRandom RNG = new SecureRandom();

    /* ══════════════════════════════════════
       HTTP 基础
       ══════════════════════════════════════ */
    private static class Resp {
        int status;
        String text;
        String location;
    }

    /** 登录态失效：教务对无会话请求返回 HTTP 901 且 body 为空，需要重新登录 */
    public static class SessionExpired extends Exception {
        public SessionExpired(String msg) {
            super(msg);
        }
    }

    private Resp request(String path, String method, Map<String, String> form, String referer)
            throws IOException {
        URL url = new URL(path.startsWith("http") ? path : BASE + path);
        long t0 = System.currentTimeMillis();
        String reqBody = form == null ? "" : encodeForm(form);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(45000);
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        conn.setRequestProperty("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        conn.setRequestProperty("Connection", "close");
        if (referer != null) conn.setRequestProperty("Referer", referer);

        String ck = cookieHeader();
        if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);

        if (form != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8");
            byte[] bytes = reqBody.getBytes(UTF8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }

        Resp r = new Resp();
        try {
            r.status = conn.getResponseCode();
            r.location = conn.getHeaderField("Location");
            collectCookies(conn);
            InputStream is = (r.status >= 400) ? conn.getErrorStream() : conn.getInputStream();
            byte[] data = readAll(is);
            r.text = decodeSmart(data);
        } finally {
            conn.disconnect();
            // 全量抓取时记录每次请求（密码字段已脱敏，响应体全文）
            try {
                Capture.net(method, url.toString(), reqBody, r.status,
                        System.currentTimeMillis() - t0, r.text);
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    /** 教务系统 HTML 是 UTF-8，JSON 接口常为 GBK：先严格试 UTF-8，失败再 GBK */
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

    private static byte[] readAll(InputStream is) throws IOException {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String encodeForm(Map<String, String> form) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    private void collectCookies(HttpURLConnection conn) {
        Map<String, List<String>> headers = conn.getHeaderFields();
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null) continue;
            if (!"set-cookie".equalsIgnoreCase(e.getKey())) continue;
            for (String sc : e.getValue()) {
                String first = sc.split(";", 2)[0];
                int idx = first.indexOf('=');
                if (idx <= 0) continue;
                cookies.put(first.substring(0, idx).trim(), first.substring(idx + 1).trim());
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

    /* ══════════════════════════════════════
       RSA 加密（PKCS#1 v1.5，对应 jsbn）
       ══════════════════════════════════════ */
    private static BigInteger b64urlToInt(String s) {
        String t = s.replace('-', '+').replace('_', '/');
        int pad = (4 - t.length() % 4) % 4;
        for (int i = 0; i < pad; i++) t += "=";
        byte[] b = android.util.Base64.decode(t, android.util.Base64.DEFAULT);
        return new BigInteger(1, b);
    }

    private static String rsaEncrypt(String plain, String modulus, String exponent)
            throws Exception {
        BigInteger n = b64urlToInt(modulus);
        BigInteger e = b64urlToInt(exponent);
        PublicKey key = KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(n, e));
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] out = cipher.doFinal(plain.getBytes(UTF8));
        return android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP);
    }

    /* ══════════════════════════════════════
       登录
       ══════════════════════════════════════ */
    public void login(String sid, String pwd) throws Exception {
        cookies.clear();

        Resp page = request("/jwglxt/xtgl/login_slogin.html", "GET", null, null);
        if (page.status >= 500) {
            throw new Exception("教务系统暂时打不开（HTTP " + page.status
                    + "），学校服务器可能在维护，过一会儿再试");
        }
        if (page.status >= 400 || page.text == null || page.text.isEmpty()) {
            throw new Exception("教务系统没有响应（HTTP " + page.status
                    + "），请检查网络或稍后重试");
        }
        String csrf = "";
        Matcher m = Pattern.compile("id=\"csrftoken\"[^>]*value=\"([^\"]*)\"")
                .matcher(page.text);
        if (m.find()) csrf = m.group(1);

        Resp pkRes = request("/jwglxt/xtgl/login_getPublicKey.html", "GET", null, null);
        String pkTxt = pkRes.text == null ? "" : pkRes.text.trim();
        if (pkRes.status >= 500) {
            throw new Exception("教务系统暂时打不开（HTTP " + pkRes.status
                    + "），学校服务器可能在维护，过一会儿再试");
        }
        if (!pkTxt.startsWith("{")) {
            throw new Exception("教务系统登录接口返回异常（HTTP " + pkRes.status
                    + "），请稍后重试");
        }
        JSONObject pk = new JSONObject(pkTxt);
        String modulus = pk.getString("modulus");
        String exponent = pk.getString("exponent");

        String enc = rsaEncrypt(pwd, modulus, exponent);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("csrftoken", csrf);
        form.put("language", "zh_CN");
        form.put("ydType", "");
        form.put("yhm", sid);
        form.put("mm", enc);
        form.put("hidMm", enc);

        Resp res = request("/jwglxt/xtgl/login_slogin.html", "POST", form,
                BASE + "/jwglxt/xtgl/login_slogin.html");

        String txt = res.text == null ? "" : res.text;
        if (txt.contains("用户名或密码不正确") || txt.contains("密码不正确")
                || txt.contains("用户不存在")) {
            throw new Exception("学号或密码不正确");
        }
        if (txt.contains("验证码") && (res.location == null
                || res.location.contains("login_slogin"))) {
            throw new Exception("教务系统要求验证码，请稍后重试或用电脑登录一次");
        }
        boolean ok = (res.location != null && !res.location.contains("login_slogin"))
                || res.status == 302
                || txt.contains("index_initMenu")
                || txt.contains("个人信息");
        if (!ok) {
            throw new Exception("登录失败，教务系统可能繁忙，请稍后重试");
        }
    }

    /* ══════════════════════════════════════
       抓取课表
       ══════════════════════════════════════ */
    public JSONObject fetchTimetable(String xnm, String xqm) throws Exception {
        String referer = BASE + "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default";
        request("/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default",
                "GET", null, null);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("xnm", xnm);
        form.put("xqm", xqm);
        form.put("kzlx", "ck");

        Resp res = request("/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151",
                "POST", form, referer);

        String txt = res.text == null ? "" : res.text.trim();
        // 教务对无会话/会话过期的请求返回 901（或 302 跳登录页）且 body 为空
        if (res.status == 901 || res.status == 401
                || (res.status == 302 && res.location != null && res.location.contains("login_slogin"))) {
            throw new SessionExpired("登录态已失效");
        }
        if (txt.contains("login_slogin") || (txt.startsWith("<") && txt.contains("用户登录"))) {
            throw new SessionExpired("登录态已失效");
        }
        if (txt.isEmpty()) {
            throw new Exception("课表接口返回空（HTTP " + res.status + "），请稍后重试");
        }
        if (txt.startsWith("<")) {
            throw new Exception("课表返回了网页而不是数据（HTTP " + res.status + "），请稍后重试");
        }
        try {
            return new JSONObject(txt);
        } catch (Exception e) {
            throw new Exception("课表数据解析失败（HTTP " + res.status + "）");
        }
    }

    /* ══════════════════════════════════════
       解析工具
       ══════════════════════════════════════ */
    /** 周次解析结果：周次集合 + 是否兜底 + 未识别片段（给诊断和上报用） */
    public static class WeekParse {
        public final List<Integer> weeks = new ArrayList<>();
        public boolean guessed = false;              // 完全没解析出来，兜底成全部周次
        public final List<String> unknown = new ArrayList<>();  // 解析不了的原始片段

        public boolean bad() {
            return guessed || !unknown.isEmpty();
        }
    }

    /**
     * 周次解析（宽松 + 兜底，永不丢课）
     * ------------------------------------------------------------
     * 教务真实写法（2026-11 实测）：
     *   4-19周 / 10周 / 4-5周,7-16周 / 1周,11-19周(单) / 6周,10-12周(双),16-18周(双)
     * 老版本只认「a-b」和「单个数字」，带 (单)/(双) 的整段被静默丢掉，
     * 于是「1周,11-19周(单)」只剩第 1 周 —— 调课课整门消失，这就是少课的根因。
     *
     * 现在：逐段解析 → 支持单双周 → 解析不了就抽片段里的数字 → 再不行兜底全周（宁多勿漏）。
     */
    public static WeekParse parseWeeksEx(String zcd) {
        WeekParse r = new WeekParse();
        TreeSet<Integer> set = new TreeSet<>();
        String s = zcd == null ? "" : zcd;
        s = s.replace('，', ',').replace('、', ',').replace('；', ',')
                .replace(';', ',').replace('（', '(').replace('）', ')')
                .replace(" ", "").replace("\u00a0", "");
        for (String raw : s.split(",")) {
            String seg = raw.trim();
            if (seg.isEmpty()) continue;
            // 去掉中文修饰，保留数字/连字符/单双标记
            String core = seg.replace("第", "").replace("周", "").trim();
            int parity = 0;                       // 0=不分单双 1=单 2=双
            if (core.contains("单")) parity = 1;
            else if (core.contains("双")) parity = 2;
            String nums = core.replaceAll("[^0-9\\-]", "");
            int a = -1, b = -1;
            Matcher m = Pattern.compile("^(\\d+)-(\\d+)$").matcher(nums);
            if (m.find()) {
                a = Integer.parseInt(m.group(1));
                b = Integer.parseInt(m.group(2));
            } else if (nums.matches("^\\d+$")) {
                a = b = Integer.parseInt(nums);
            } else {
                // 兜底一：片段里出现过的数字（如「11周-19周」「第11周」等奇怪写法）
                List<Integer> ns = new ArrayList<>();
                Matcher mm = Pattern.compile("\\d+").matcher(core);
                while (mm.find()) ns.add(Integer.parseInt(mm.group()));
                if (ns.size() == 1) {
                    a = b = ns.get(0);
                } else if (ns.size() >= 2) {
                    a = ns.get(0);
                    b = ns.get(1);
                }
            }
            if (a < 0 || b < 0) {
                r.unknown.add(seg);
                continue;
            }
            if (b < a) { int t = a; a = b; b = t; }
            if (b > 40) b = 40;
            for (int i = Math.max(1, a); i <= b; i++) {
                if (parity == 1 && i % 2 == 0) continue;
                if (parity == 2 && i % 2 == 1) continue;
                set.add(i);
            }
        }
        if (set.isEmpty()) {
            // 兜底二：宁可多显示一门，也不能让整门课消失
            r.guessed = true;
            String tag = s.trim().isEmpty() ? "(空)" : s.trim();
            if (!r.unknown.contains(tag)) r.unknown.add(tag);
            for (int i = 1; i <= 19; i++) set.add(i);
        }
        r.weeks.addAll(set);
        return r;
    }

    public static List<Integer> parseWeeks(String zcd) {
        return parseWeeksEx(zcd).weeks;
    }

    public static int[] parseJcs(String jcs) {
        Matcher m = Pattern.compile("(\\d+)\\s*-\\s*(\\d+)").matcher(jcs == null ? "" : jcs);
        if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        String digits = (jcs == null ? "" : jcs).replaceAll("\\D", "");
        int n = digits.isEmpty() ? 1 : Integer.parseInt(digits);
        return new int[]{n, n};
    }

    /* ══════════════════════════════════════
       空闲教室查询（场地借用模块 cdjy）
       week: 1-30 周次；day: 1-7 星期；jcs: 节次数组（1-12）
       ══════════════════════════════════════ */
    public JSONObject fetchFreeRooms(String xqh, String xnm, String xqm,
                                     int week, int day, int[] jcs) throws Exception {
        String page = "/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155";
        request(page, "GET", null, null);

        int zcd = (week >= 1 && week <= 30) ? (1 << (week - 1)) : 0;
        int jcd = 0;
        if (jcs != null) {
            for (int jc : jcs) {
                if (jc >= 1 && jc <= 12) jcd |= (1 << (jc - 1));
            }
        }
        if (jcd == 0) jcd = (1 << 12) - 1;

        Map<String, String> form = new LinkedHashMap<>();
        form.put("xqh_id", xqh);
        form.put("xnm", xnm);
        form.put("xqm", xqm);
        form.put("cdlb_id", "");
        form.put("cdejlb_id", "");
        form.put("qszws", "");
        form.put("jszws", "");
        form.put("cdmc", "");
        form.put("cd_id", "");
        form.put("lh", "");
        form.put("jyfs", "0");
        form.put("cdjylx", "");
        form.put("zcd", String.valueOf(zcd));
        form.put("xqj", String.valueOf(day));
        form.put("jcd", String.valueOf(jcd));
        form.put("_search", "false");
        form.put("nd", String.valueOf(System.currentTimeMillis()));
        form.put("rows", "200");
        form.put("page", "1");
        form.put("sidx", "");
        form.put("sord", "asc");
        form.put("queryModel.showCount", "200");
        form.put("queryModel.currentPage", "1");
        form.put("queryModel.sortName", "");
        form.put("queryModel.sortOrder", "asc");

        Resp res = request("/jwglxt/cdjy/cdjy_cxKxcdlb.html?doType=query&gnmkdm=N2155",
                "POST", form, BASE + page);
        if (res.status == 901 || res.status == 401) {
            throw new SessionExpired("会话过期");
        }
        String txt = res.text == null ? "" : res.text;
        if (txt.trim().isEmpty()) throw new SessionExpired("会话过期");

        JSONObject out = new JSONObject(txt);
        JSONArray items = out.optJSONArray("items");
        JSONArray list = new JSONArray();
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                JSONObject o = new JSONObject();
                o.put("name", it.optString("cdmc"));
                o.put("cat", it.optString("cdlbmc"));
                o.put("bld", it.optString("jxlmc"));
                o.put("seats", it.optString("zws"));
                list.put(o);
            }
        }
        JSONObject ret = new JSONObject();
        ret.put("total", out.optInt("totalCount", list.length()));
        ret.put("rooms", list);
        return ret;
    }

}
