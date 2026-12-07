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
 * 无缝自动换 IP —— 调度器
 *
 * 拿到 API 返回的 IP 后：
 *   1. 写入 prefs 的 SOCKS 地址/端口（启动隧道时读这里，是关键）
 *   2. 隧道运行中：额外调 native TProxyUpdateServer 热更新内存，不断网
 *   3. 通知界面刷新显示新 IP
 */
public class IpAutoSwitcher {

    private final Context ctx;
    private final Preferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService timer;
    private volatile boolean switching = false;
    private Runnable onApplied; // 拿到新 IP 后通知界面刷新

    public IpAutoSwitcher(Context ctx, Preferences prefs) {
        this.ctx = ctx;
        this.prefs = prefs;
    }

    /** 设置 IP 应用成功后的界面刷新回调（运行在主线程） */
    public void setOnApplied(Runnable r) {
        this.onApplied = r;
    }

    /** 记录上次成功切换的时间（只在本 APP 内有效，APP 重启后仍在 SharedPreferences 里） */
    private static final String RT_PREFS = "xk_runtime";
    private static final String RT_LAST_SWITCH = "last_switch_ms";

    private long lastSwitchMs() {
        return ctx.getSharedPreferences(RT_PREFS, Context.MODE_PRIVATE)
                .getLong(RT_LAST_SWITCH, 0L);
    }

    private void markSwitched() {
        ctx.getSharedPreferences(RT_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(RT_LAST_SWITCH, System.currentTimeMillis()).apply();
    }

    /**
     * 启动定时切换（智能调度）
     * 首次延迟 = 距上次切换的剩余时间：IP 还新鲜就不急着切，过期了才立即切。
     * 这样冷启动不会白耗一次提取额度。
     */
    public void start(final int intervalSec, final String apikey, final String sign,
                      final boolean socks5, final String area) {
        stop();
        long intervalMs = intervalSec * 1000L;
        long elapsed = System.currentTimeMillis() - lastSwitchMs();
        long firstDelayMs = intervalMs - elapsed;
        if (firstDelayMs < 0) firstDelayMs = 0;

        final long initialDelay = firstDelayMs;
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleAtFixedRate(new Runnable() {
            @Override public void run() { once(apikey, sign, socks5, area); }
        }, initialDelay, intervalSec, TimeUnit.SECONDS);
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

                // ★ 关键修复：写入 SOCKS 配置，启动隧道时读的就是这个
                prefs.setSocksAddress(p.ip);
                prefs.setSocksPort(p.port);

                // 记录切换时间，让下次启动能算出 IP 是否还新鲜（手动/自动切换都记）
                markSwitched();

                boolean running = TProxyService.isTunnelRunning();
                boolean hot = false;
                if (running) {
                    // 隧道运行中：热更新上游地址，新连接走新 IP，不断网
                    hot = TProxyService.updateUpstream(p.ip, p.port);
                }

                // 刷新界面上的 SOCKS 地址/端口输入框
                if (onApplied != null) onApplied.run();

                String msg;
                if (!running) {
                    msg = "已设置 " + p.ip + ":" + p.port + "，点连接启动代理";
                } else if (hot) {
                    msg = "已无缝切换到 " + p.ip + ":" + p.port;
                } else {
                    msg = "已保存 " + p.ip + "，请断开重连生效";
                }
                toast(msg);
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
}
