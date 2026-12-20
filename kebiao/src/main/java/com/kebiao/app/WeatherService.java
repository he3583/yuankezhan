package com.kebiao.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 天气服务
 *
 * 之前只用了 Open-Meteo（国外），国内网络经常连不上，前端又是「拿不到就静默隐藏」，
 * 表现就是天气整块消失。现在改成三级降级，前两级都是国内可直连的免费接口，无需 Key：
 *
 *   1) 中国天气网数据镜像 t.weather.itboy.net —— 实况 + 今日高低温 + 天气现象 + 生活提示
 *   2) 中国天气网 d1.weather.com.cn 实况（需要 Referer）
 *   3) Open-Meteo —— 国外，仅作最后兜底
 *
 * 位置固定：陕西省咸阳市渭城区文林路（咸阳 101110200）
 */
public class WeatherService {

    /** 咸阳市 */
    private static final String CITY_CODE = "101110200";
    private static final double LAT = 34.3499;
    private static final double LON = 108.7090;
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0 Mobile Safari/537.36";

    private static final Pattern NUM = Pattern.compile("(-?\\d+)");

    /** 依次尝试三个数据源 */
    /** 按坐标取天气：定位拿到的经纬度直接用，失败再退回默认城市 */
    public static JSONObject fetch(double lat, double lon) throws Exception {
        try {
            return fromOpenMeteo(lat, lon);
        } catch (Exception ignored) {
        }
        return fetch();
    }

    public static JSONObject fetch() throws Exception {
        Exception last = null;
        try {
            return fromItboy();
        } catch (Exception e) {
            last = e;
        }
        try {
            return fromWeatherComCn();
        } catch (Exception e) {
            last = e;
        }
        try {
            return fromOpenMeteo();
        } catch (Exception e) {
            last = e;
        }
        throw last != null ? last : new Exception("天气服务不可用");
    }

    /* ── 源 1：itboy（中国天气网数据） ── */
    private static JSONObject fromItboy() throws Exception {
        String body = get("http://t.weather.itboy.net/api/weather/city/" + CITY_CODE, null);
        JSONObject root = new JSONObject(body);
        if (root.optInt("status", 0) != 200) throw new Exception("itboy status " + root.optInt("status"));

        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new Exception("itboy no data");

        JSONObject today = null;
        JSONArray fc = data.optJSONArray("forecast");
        if (fc != null && fc.length() > 0) today = fc.optJSONObject(0);

        JSONObject out = new JSONObject();
        int temp = (int) Math.round(data.optDouble("wendu", 0));
        out.put("temp", temp);
        out.put("desc", today != null ? today.optString("type", "") : "");
        out.put("humidity", data.optString("shidu", ""));
        out.put("quality", data.optString("quality", ""));
        out.put("ganmao", data.optString("ganmao", ""));
        if (today != null) {
            int hi = firstInt(today.optString("high", ""), temp);
            int lo = firstInt(today.optString("low", ""), temp);
            out.put("tmax", hi);
            out.put("tmin", lo);
            out.put("wind", today.optString("fx", "") + today.optString("fl", ""));
            out.put("notice", today.optString("notice", ""));
            out.put("sunrise", today.optString("sunrise", ""));
            out.put("sunset", today.optString("sunset", ""));
        }
        out.put("updatedAt", System.currentTimeMillis());
        out.put("src", "itboy");
        return out;
    }

    /* ── 源 2：中国天气网实况 ── */
    private static JSONObject fromWeatherComCn() throws Exception {
        String body = get("http://d1.weather.com.cn/sk_2d/" + CITY_CODE + ".html?_="
                + System.currentTimeMillis(), "http://www.weather.com.cn/");
        int a = body.indexOf('{');
        int b = body.lastIndexOf('}');
        if (a < 0 || b <= a) throw new Exception("weather.com.cn 返回格式异常");
        JSONObject sk = new JSONObject(body.substring(a, b + 1));

        JSONObject out = new JSONObject();
        double t = sk.optDouble("temp", 0);
        out.put("temp", (int) Math.round(t));
        out.put("desc", sk.optString("weather", ""));
        out.put("humidity", sk.optString("SD", ""));
        out.put("wind", sk.optString("WD", "") + sk.optString("WS", ""));
        out.put("quality", sk.optString("aqi", "").isEmpty() ? "" : ("AQI " + sk.optString("aqi", "")));
        out.put("updatedAt", System.currentTimeMillis());
        out.put("src", "weather.com.cn");
        return out;
    }

    /* ── 源 3：Open-Meteo（国外，兜底） ── */
    private static JSONObject fromOpenMeteo() throws Exception {
        return fromOpenMeteo(LAT, LON);
    }

    /** 指定经纬度的天气：图片导入模式没有学校可依据，直接用定位 */
    private static JSONObject fromOpenMeteo(double lat, double lon) throws Exception {
        String url = "https://api.open-meteo.com/v1/forecast"
                + "?latitude=" + lat + "&longitude=" + lon
                + "&current=temperature_2m,weather_code,is_day"
                + "&daily=temperature_2m_max,temperature_2m_min"
                + "&forecast_days=1&timezone=Asia%2FShanghai";
        JSONObject raw = new JSONObject(get(url, null));
        JSONObject cur = raw.getJSONObject("current");

        int code = cur.optInt("weather_code", -1);
        boolean isDay = cur.optInt("is_day", 1) == 1;
        String[] desc = describe(code, isDay);

        JSONObject out = new JSONObject();
        out.put("temp", (int) Math.round(cur.optDouble("temperature_2m", 0)));
        out.put("desc", desc[0]);
        JSONObject daily = raw.optJSONObject("daily");
        if (daily != null) {
            JSONArray mx = daily.optJSONArray("temperature_2m_max");
            JSONArray mn = daily.optJSONArray("temperature_2m_min");
            if (mx != null && mx.length() > 0) out.put("tmax", (int) Math.round(mx.optDouble(0, 0)));
            if (mn != null && mn.length() > 0) out.put("tmin", (int) Math.round(mn.optDouble(0, 0)));
        }
        out.put("updatedAt", System.currentTimeMillis());
        out.put("src", "open-meteo");
        return out;
    }

    /* ── 工具 ── */
    private static String get(String url, String referer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "*/*");
        if (referer != null) conn.setRequestProperty("Referer", referer);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private static int firstInt(String s, int def) {
        if (s == null) return def;
        Matcher m = NUM.matcher(s);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    /** WMO 天气码 -> 中文描述（仅 Open-Meteo 用） */
    public static String[] describe(int code, boolean isDay) {
        switch (code) {
            case 0: return new String[]{"晴", isDay ? "day" : "night"};
            case 1: return new String[]{"晴间多云", isDay ? "day" : "night"};
            case 2: return new String[]{"多云", "cloud"};
            case 3: return new String[]{"阴", "cloud"};
            case 45: case 48: return new String[]{"雾", "fog"};
            case 51: case 53: case 55: return new String[]{"毛毛雨", "rain"};
            case 56: case 57: return new String[]{"冻雨", "rain"};
            case 61: return new String[]{"小雨", "rain"};
            case 63: return new String[]{"中雨", "rain"};
            case 65: return new String[]{"大雨", "rain"};
            case 66: case 67: return new String[]{"冻雨", "rain"};
            case 71: return new String[]{"小雪", "snow"};
            case 73: return new String[]{"中雪", "snow"};
            case 75: return new String[]{"大雪", "snow"};
            case 77: return new String[]{"雪粒", "snow"};
            case 80: case 81: return new String[]{"阵雨", "rain"};
            case 82: return new String[]{"强阵雨", "rain"};
            case 85: case 86: return new String[]{"阵雪", "snow"};
            case 95: return new String[]{"雷阵雨", "thunder"};
            case 96: case 99: return new String[]{"雷阵雨伴冰雹", "thunder"};
            default: return new String[]{"未知", "cloud"};
        }
    }
}
