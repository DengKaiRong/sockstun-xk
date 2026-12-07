package hev.sockstun;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 星空代理 API 封装
 * 官网: https://www.xkdaili.com/aspx/APIGet.aspx
 *
 * 用法:
 *   XkdailiApi.fetch(apikey, sign, 1, true, "", new XkdailiApi.Callback() {
 *       public void onSuccess(List<ProxyIp> ips) { ... }
 *       public void onError(String msg) { ... }
 *   });
 */
public class XkdailiApi {

    // 官网给了两个接口域名，一个不通换另一个
    private static final String[] API_HOSTS = {
            "http://api1.xkdaili.com/tools/XApi.ashx",
            "http://api2.xkdaili.com/tools/XApi.ashx"
    };

    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 提取到的一个代理 IP */
    public static class ProxyIp {
        public String ip;
        public int port;
        public String prov;
        public String city;
        public long expireAt; // 本地记录的过期时间戳(ms)，用于自动切换

        @Override
        public String toString() {
            return ip + ":" + port + " (" + prov + " " + city + ")";
        }
    }

    public interface Callback {
        void onSuccess(List<ProxyIp> ips);
        void onError(String msg);
    }

    /** 异步提取（会自动切回主线程回调） */
    public static void fetch(final String apikey, final String sign, final int qty,
                             final boolean socks5, final String areaCode,
                             final Callback callback) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<ProxyIp> ips = fetchSync(apikey, sign, qty, socks5, areaCode);
                    MAIN.post(new Runnable() {
                        @Override public void run() { callback.onSuccess(ips); }
                    });
                } catch (final Exception e) {
                    MAIN.post(new Runnable() {
                        @Override public void run() {
                            callback.onError("提取失败: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    /** 同步提取（不要在 UI 线程直接调） */
    public static List<ProxyIp> fetchSync(String apikey, String sign, int qty,
                                          boolean socks5, String areaCode) throws Exception {
        String lastErr = "未知错误";

        for (String host : API_HOSTS) {
            StringBuilder url = new StringBuilder(host);
            url.append("?apikey=").append(enc(apikey));
            url.append("&sign=").append(enc(sign));
            url.append("&qty=").append(qty);
            url.append("&format=json");
            url.append("&split=0");
            if (socks5) url.append("&s=5");          // s=5 表示 SOCKS5 协议
            if (areaCode != null && !areaCode.isEmpty())
                url.append("&area=").append(enc(areaCode));

            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url.toString()).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);

                int code = conn.getResponseCode();
                if (code != 200) {
                    lastErr = "HTTP " + code;
                    continue;
                }

                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                String body = sb.toString().trim();
                JSONObject json = new JSONObject(body);
                int status = json.optInt("status", -1);
                String info = json.optString("info", "");

                if (status != 100) {
                    lastErr = "[" + status + "] " + info + " " + explain(status);
                    continue; // 状态码非100，换下一个域名重试
                }

                JSONArray data = json.optJSONArray("data");
                if (data == null || data.length() == 0) {
                    lastErr = "返回成功但没有 IP 数据";
                    continue;
                }

                List<ProxyIp> result = new ArrayList<>();
                long expire = System.currentTimeMillis();
                //  expire 由调用方根据套餐时效设置，这里先留空标记
                for (int i = 0; i < data.length(); i++) {
                    JSONObject item = data.getJSONObject(i);
                    ProxyIp p = new ProxyIp();
                    p.ip = item.optString("ip");
                    p.port = item.optInt("port");
                    p.prov = item.optString("prov");
                    p.city = item.optString("city");
                    p.expireAt = expire;
                    result.add(p);
                }
                return result;

            } catch (Exception e) {
                lastErr = e.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new Exception(lastErr);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** 把网站的状态码翻译成人话 */
    public static String explain(int status) {
        switch (status) {
            case 201: return "请求格式不正确";
            case 202: return "密钥验证失败，检查 apikey/sign";
            case 203: return "白名单个数超限";
            case 204: return "套餐已过期，去网站续费";
            case 205: return "套餐提取数量已达上限";
            case 206: return "暂无可用 IP，稍后再试";
            case 207: return "提取机器超出服务范围";
            case 208: return "数量已用完";
            case 211: return "需要先在网站添加白名单";
            case 302: return "API 订单过期";
            case 303: return "单次请求数量超出最大值";
            case 403: return "访问太频繁被拉黑，等一会儿";
            case 406: return "提取频率过快，调大间隔";
            case 430: return "请使用国内地区白名单";
            case 432: return "账密错误";
            case 436: return "代理未授权或已超出使用时长";
            default: return "";
        }
    }
}
