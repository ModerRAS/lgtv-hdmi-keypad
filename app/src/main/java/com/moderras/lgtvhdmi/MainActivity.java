package com.moderras.lgtvhdmi;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;

/**
 * 芝杜盒子上的"HDMI 遥控器"：
 * 打开后按 1/2/3/4 就让 LG 电视切到 HDMI 1/2/3/4。
 * 8 = SSDP 搜索电视，9 = 配对（电视端按确认），0 = 看当前输入。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "lgtv";
    private static final String BG = "#0d0f13";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private TextView header;
    private TextView big;
    private TextView status;

    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        applyIntent(getIntent());
        buildUi();
        refreshHeader();
        // 注意：这里故意不连电视。启动就连会先弹一次授权，
        // 没人点就废掉；等用户第一次按键再连，整个会话只弹一次。
        if (prefs.getString("ip", "").isEmpty()) {
            new Thread(() -> {
                try {
                    String ip = Ssap.discover(3000);
                    if (ip != null) {
                        prefs.edit().putString("ip", ip).apply();
                        ui.post(this::refreshHeader);
                    }
                } catch (Exception ignored) {
                }
            }, "autodiscover").start();
        }
    }

    private Thread keepalive;

    @Override
    protected void onResume() {
        super.onResume();
        startKeepalive();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopKeepalive();
    }

    /** 每 20 秒 ping 一次，保住这条会话，避免重连时电视又要人点"同意"。 */
    private void startKeepalive() {
        stopKeepalive();
        keepalive = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(20000);
                } catch (InterruptedException e) {
                    return;
                }
                Ssap.ping();
            }
        }, "keepalive");
        keepalive.setDaemon(true);
        keepalive.start();
    }

    private void stopKeepalive() {
        if (keepalive != null) {
            keepalive.interrupt();
            keepalive = null;
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        applyIntent(intent);
        refreshHeader();
    }

    /** 允许 adb 直接配置：am start ... --es ip 1.2.3.4 --es key XXXX */
    private void applyIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String ip = intent.getStringExtra("ip");
        String key = intent.getStringExtra("key");
        SharedPreferences.Editor e = prefs.edit();
        if (ip != null && !ip.isEmpty()) {
            e.putString("ip", ip);
        }
        if (key != null && !key.isEmpty()) {
            e.putString("key", key);
        }
        e.apply();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor(BG));
        int pad = dp(48);
        root.setPadding(pad, pad, pad, pad);

        header = new TextView(this);
        header.setTextColor(Color.parseColor("#8b94a3"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        header.setGravity(Gravity.CENTER);

        big = new TextView(this);
        big.setText("HDMI");
        big.setTextColor(Color.WHITE);
        big.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84);
        big.setGravity(Gravity.CENTER);
        big.setPadding(0, dp(10), 0, dp(10));

        status = new TextView(this);
        status.setText("按 1 / 2 / 3 / 4 切换 HDMI（首次要在电视上点一次确认）");
        status.setTextColor(Color.parseColor("#b7c0cf"));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        status.setGravity(Gravity.CENTER);

        TextView hint = new TextView(this);
        hint.setText("8 搜索电视   9 配对   0 当前输入   返回键退出");
        hint.setTextColor(Color.parseColor("#5d6675"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(30), 0, 0);

        root.addView(header);
        root.addView(big);
        root.addView(status);
        root.addView(hint);
        setContentView(root);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void refreshHeader() {
        String ip = prefs.getString("ip", "");
        String key = prefs.getString("key", "");
        String state;
        if (ip.isEmpty()) {
            state = "未找到电视";
        } else if (key.isEmpty()) {
            state = ip + " · 未配对";
        } else {
            state = ip;
        }
        header.setText("HDMI 切换  ·  " + state);
    }

    private void say(String text) {
        status.setText(text);
    }

    // ------------------------------------------------------------- 按键

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event.getRepeatCount() > 0) {
            return true;
        }
        int n = hdmiOf(keyCode);
        if (n > 0) {
            switchTo(n);
            return true;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_8:
                discover();
                return true;
            case KeyEvent.KEYCODE_9:
                pair();
                return true;
            case KeyEvent.KEYCODE_0:
                probeCurrent();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
                showHelp();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private int hdmiOf(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_4) {
            return keyCode - KeyEvent.KEYCODE_1 + 1;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_1 && keyCode <= KeyEvent.KEYCODE_NUMPAD_4) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_1 + 1;
        }
        return 0;
    }

    private void showHelp() {
        say("1-4 切 HDMI · 8 搜电视 · 9 配对 · 0 当前输入");
    }

    // ------------------------------------------------------------- 动作

    private void switchTo(final int n) {
        final String ip = prefs.getString("ip", "");
        final String key = prefs.getString("key", "");
        if (ip.isEmpty()) {
            say("还没找到电视，先按 8");
            return;
        }
        if (key.isEmpty()) {
            say("还没配对，先按 9");
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        big.setText("HDMI " + n);
        big.setTextColor(Color.parseColor("#d7003a"));
        say("正在切换…");
        // 电视对未签名客户端每个新会话都要授权；超过 2 秒还没成，八成是在等你去点
        ui.postDelayed(() -> {
            if (busy) {
                say("电视上弹了「允许此设备控制电视」，用遥控器点一下（最多等 90 秒）");
            }
        }, 2000);

        new Thread(() -> {
            String msg;
            boolean ok = true;
            long t0 = System.currentTimeMillis();
            String useIp = prefs.getString("ip", "");
            try {
                // 没有地址就先 SSDP 找一台
                if (useIp.isEmpty()) {
                    useIp = Ssap.discover(3000);
                    if (useIp == null) {
                        throw new IOException("没找到电视（要开机，且和盒子在同一网段）");
                    }
                    prefs.edit().putString("ip", useIp).apply();
                }
                String fresh = Ssap.switchInput(useIp, key, n);
                if (fresh != null && !fresh.equals(key)) {
                    prefs.edit().putString("key", fresh).apply();
                }
                msg = "已切到 HDMI " + n;
            } catch (Exception ex) {
                // 电视换了 IP（DHCP 重新分配）：重找一次再试
                boolean healed = false;
                String foundIp = null;
                try {
                    foundIp = Ssap.discover(2500);
                    if (foundIp != null && !foundIp.equals(useIp)) {
                        prefs.edit().putString("ip", foundIp).apply();
                        Ssap.dropLive();
                        String fresh = Ssap.switchInput(foundIp, key, n);
                        if (fresh != null && !fresh.equals(key)) {
                            prefs.edit().putString("key", fresh).apply();
                        }
                        healed = true;
                    }
                } catch (Exception ignored) {
                }
                if (healed) {
                    msg = "已切到 HDMI " + n + "（电视地址变成 " + foundIp + "）";
                } else {
                    ok = false;
                    msg = "切换失败：" + ex.getMessage();
                }
            }
            final String fmsg = msg;
            final boolean fok = ok;
            ui.post(() -> {
                say(fmsg);
                big.setTextColor(fok ? Color.WHITE : Color.parseColor("#ff9db1"));
                busy = false;
                refreshHeader();
            });
        }, "switch-hdmi").start();
    }

    private void discover() {
        say("正在搜索局域网里的 LG 电视…");
        new Thread(() -> {
            try {
                String ip = Ssap.discover(3000);
                if (ip == null) {
                    ui.post(() -> say("没找到电视（电视要开机且在同一网段）"));
                    return;
                }
                prefs.edit().putString("ip", ip).apply();
                ui.post(() -> {
                    refreshHeader();
                    say("找到电视 " + ip + "，按 9 配对");
                });
            } catch (Exception ex) {
                ui.post(() -> say("搜索失败：" + ex.getMessage()));
            }
        }, "discover").start();
    }

    private void pair() {
        final String ip = prefs.getString("ip", "");
        if (ip.isEmpty()) {
            say("先按 8 搜索电视");
            return;
        }
        say("请在电视上按「确认」…");
        new Thread(() -> {
            try {
                String key = Ssap.pair(ip);
                prefs.edit().putString("key", key).apply();
                ui.post(() -> {
                    refreshHeader();
                    say("配对成功，按 1-4 就能切了");
                });
            } catch (Exception ex) {
                ui.post(() -> say("配对失败：" + ex.getMessage()));
            }
        }, "pair").start();
    }

    private void probeCurrent() {
        final String ip = prefs.getString("ip", "");
        final String key = prefs.getString("key", "");
        if (ip.isEmpty() || key.isEmpty()) {
            return;
        }
        new Thread(() -> {
            try {
                int n = Ssap.currentInput(ip, key);
                ui.post(() -> {
                    if (n > 0) {
                        big.setText("HDMI " + n);
                        big.setTextColor(Color.WHITE);
                        say("电视当前在 HDMI " + n);
                    } else {
                        big.setText("HDMI");
                        say("电视当前不在 HDMI 输入");
                    }
                });
            } catch (Exception ex) {
                ui.post(() -> say("连不上电视：" + ex.getMessage()));
            }
        }, "probe").start();
    }
}
