package hev.sockstun;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 无缝自动换 IP —— 方案 C 配套调度器
 *
 * 与旧版 IpAutoSwitcher.java 的区别：
 *   旧版：断开 → 改 prefs → 重连（断网 2~5 秒）
 *   新版：直接调 native TProxyUpdateServer 改内存里的上游地址（隧道不断）
 *
 * 前提：按 hev-jni.c.patch.md 改过 C 代码并重新编译过 so
 */
public class IpAutoSwitcher {

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService timer;
    private volatile boolean switching = false;

    public IpAutoSwitcher(Context ctx) {
        this.ctx = ctx;
    }

    /** 启动定时切换 */
    public void start(final int intervalSec, final String apikey, final String sign,
                      final boolean socks5, final String area) {
        stop();
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleAtFixedRate(new Runnable() {
            @Override public void run() { once(apikey, sign, socks5, area); }
        }, 0, intervalSec, TimeUnit.SECONDS);
    }

    public void stop() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
    }

    public boolean isRunning() {
        return timer != null && !timer.isShutdown();
    }

    /** 立刻换 IP（手动按钮也调这个） */
    public void once(final String apikey, final String sign,
                     final boolean socks5, final String area) {
        if (switching) return;
        switching = true;

        XkdailiApi.fetch(apikey, sign, 1, socks5, area, new XkdailiApi.Callback() {
            @Override
            public void onSuccess(List<XkdailiApi.ProxyIp> ips) {
                switching = false;
                if (ips == null || ips.isEmpty()) return;
                XkdailiApi.ProxyIp p = ips.get(0);

                boolean ok;
                if (TProxyService.isTunnelRunning()) {
                    // ★ 核心：隧道运行中，热更新上游地址，不断网
                    ok = TProxyService.updateUpstream(p.ip, p.port);
                } else {
                    // 隧道没开：只存配置，等用户点连接时自动生效
                    SharedConfig.save(ctx, p.ip, p.port);
                    ok = true;
                }

                toast(ok ? "已无缝切换到 " + p.ip + ":" + p.port
                         : "切换失败，请重连代理");
            }

            @Override
            public void onError(String msg) {
                switching = false;
                toast(msg);
            }
        });
    }

    private void toast(final String msg) {
        main.post(new Runnable() {
            @Override public void run() {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 用 SharedPreferences 暂存未连接时的配置 */
    static class SharedConfig {
        private static final String NAME = "xk_pending";
        static void save(Context ctx, String ip, int port) {
            ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
                    .putString("ip", ip).putInt("port", port).apply();
        }
    }
}
