package app.fds.experiment.wifiprobe;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.util.SparseIntArray;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.os.SystemClock;
import android.widget.CheckBox;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Public-API-only experiment. Never starts ADB or alters debugging settings. */
public final class ProbeActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private WifiManager wifi;
    private ConnectivityManager connectivity;
    private WifiManager.LocalOnlyHotspotReservation reservation;
    private ConnectivityManager.NetworkCallback networkCallback;
    private TextView log;
    private Button start;
    private Button stop;
    private boolean running;
    private boolean pendingHotspot;
    private boolean observedAvailable;
    private long generation;
    private CheckBox detailed;
    private boolean detailedRequested;
    private long experimentStarted;
    private long hotspotReady;
    private long requestStarted;
    private String ownSsid;
    private BroadcastReceiver scanReceiver;
    private Spinner trialPicker;
    // 0: default encrypted hotspot + directed request; 1/2: bounded band visibility test.
    private int trial;
    private static final String[] TRIALS = {
        "默认加密热点：定向扫描连接", "2.4 GHz：短时热点可见性", "5 GHz：短时热点可见性"
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        wifi = getApplicationContext().getSystemService(WifiManager.class);
        connectivity = getSystemService(ConnectivityManager.class);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 48, 40, 32);
        TextView heading = new TextView(this);
        heading.setText("FDS Wi-Fi Probe 0.3.1");
        heading.setTextSize(27);
        layout.addView(heading);
        TextView description = new TextView(this);
        description.setText("独立网络实验 · 不需要 Shell 或 Root。\n请先关闭个人热点，保持移动数据和 Wi-Fi 开启，但不要连接外部 Wi-Fi。实验约 1 分钟，可能短暂影响 Wi-Fi。");
        layout.addView(description);
        detailed = new CheckBox(this);
        detailed.setText("增强扫描诊断（需精确位置权限；只比较临时热点名称，不记录附近网络）");
        detailed.setChecked(true);
        layout.addView(detailed);
        trialPicker = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, TRIALS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        trialPicker.setAdapter(adapter);
        layout.addView(trialPicker);
        start = new Button(this);
        start.setText("开始单机连接实验");
        start.setOnClickListener(v -> requestStart());
        layout.addView(start);
        stop = new Button(this);
        stop.setText("停止并释放网络");
        stop.setEnabled(false);
        stop.setOnClickListener(v -> finishProbe("用户停止"));
        layout.addView(stop);
        Button copy = new Button(this);
        copy.setText("复制诊断报告");
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("FDS Wi-Fi Probe", log.getText()));
        });
        layout.addView(copy);
        ScrollView scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextIsSelectable(true);
        log.setTextSize(14);
        scroll.addView(log);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        line("SDK=" + Build.VERSION.SDK_INT);
        if (wifi == null || connectivity == null) {
            line("系统 Wi-Fi/连接服务不可用");
            start.setEnabled(false);
        } else {
            line("STA+AP 并发支持=" + wifi.isStaApConcurrencySupported());
            if (Build.VERSION.SDK_INT >= 31) {
                line("本地双 STA 支持=" + wifi.isStaConcurrencyForLocalOnlyConnectionsSupported());
            }
        }
    }

    private void line(String message) {
        String elapsed = experimentStarted == 0 ? "" : "[" + (SystemClock.elapsedRealtime() - experimentStarted) + " ms] ";
        log.append(elapsed + message + "\n");
    }

    private String[] permissions() {
        return Build.VERSION.SDK_INT >= 33
            ? new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}
            : new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void requestStart() {
        if (running || pendingHotspot) return;
        trial = trialPicker.getSelectedItemPosition();
        detailedRequested = trial != 0 || detailed.isChecked();
        if (trial != 0) {
            if (Build.VERSION.SDK_INT < 36) {
                line("指定热点频段需要 Android 16（SDK 36）以上。");
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("短时开放热点实验")
                    .setMessage("Android 16.0 的公开频段配置默认创建无密码本地热点，附近设备可能连接。仅在私人、可信环境测试；不共享互联网、不请求连接、不启动无线调试，扫描后立即关闭（热点启动后最多 12 秒）。请先关闭无线调试和个人热点。")
                    .setNegativeButton("取消", (d, w) -> {})
                    .setPositiveButton("确认短时扫描", (d, w) -> requestRuntimePermissions())
                    .show();
            return;
        }
        requestRuntimePermissions();
    }

    private void requestRuntimePermissions() {
        for (String p : permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(permissions(), 1);
                return;
            }
        }
        continueWithScanPermission();
    }

    private void continueWithScanPermission() {
        if (detailedRequested && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, 2);
            return;
        }
        begin();
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] results) {
        super.onRequestPermissionsResult(code, p, results);
        if (code == 2) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                line("精确位置权限未授予，增强诊断停止。可自行取消勾选后运行普通实验。");
                return;
            }
            begin();
            return;
        }
        if (code != 1) return;
        for (String required : permissions()) {
            if (checkSelfPermission(required) != PackageManager.PERMISSION_GRANTED) {
                line("权限未授予：实验停止，不尝试替代方式。");
                return;
            }
        }
        continueWithScanPermission();
    }

    @SuppressWarnings("deprecation")
    private void begin() {
        if (running || pendingHotspot || isFinishing() || wifi == null || connectivity == null) return;
        experimentStarted = SystemClock.elapsedRealtime();
        hotspotReady = 0;
        requestStarted = 0;
        ownSsid = null;
        line("--- 新实验 0.3.1：" + TRIALS[trial] + "，增强扫描=" + detailedRequested + " ---");
        if (detailedRequested) {
            LocationManager location = getSystemService(LocationManager.class);
            if (location == null || !location.isLocationEnabled()) {
                line("系统定位开关未打开，无法执行增强 Wi-Fi 扫描。请自行打开或取消勾选。");
                return;
            }
        }
        if (!wifi.isWifiEnabled()) { line("请先在系统设置开启 Wi-Fi。"); return; }
        Network active = connectivity.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : connectivity.getNetworkCapabilities(active);
        WifiInfo before = wifi.getConnectionInfo();
        if ((caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                || (before != null && before.getNetworkId() >= 0)) {
            line("已有 Wi-Fi 连接，请手动断开后重试，避免干扰现有网络。");
            return;
        }
        if (!wifi.isStaApConcurrencySupported()) {
            line("设备未声明 STA+AP 并发支持。本次仍记录临时热点启动结果，不请求自连。");
        }
        running = true;
        pendingHotspot = true;
        observedAvailable = false;
        start.setEnabled(false);
        detailed.setEnabled(false);
        trialPicker.setEnabled(false);
        stop.setEnabled(true);
        final long id = ++generation;
        main.postDelayed(() -> { if (running && generation == id) finishProbe("总时限到达"); }, trial == 0 ? 85000 : 30000);
        try {
            WifiManager.LocalOnlyHotspotCallback callback = new WifiManager.LocalOnlyHotspotCallback() {
                @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                    pendingHotspot = false;
                    if (!running || generation != id) {
                        r.close();
                        if (!isFinishing()) start.setEnabled(true);
                        return;
                    }
                    reservation = r;
                    hotspotReady = SystemClock.elapsedRealtime();
                    line("H1：临时热点已启动");
                    if (!wifi.isStaApConcurrencySupported()) {
                        finishProbe("未声明并发支持，停止");
                        return;
                    }
                    try {
                        SoftApConfiguration config = r.getSoftApConfiguration();
                        ownSsid = config.getSsid();
                        line("热点安全类型=" + config.getSecurityType());
                        if (ownSsid == null || ownSsid.isEmpty()) { finishProbe("系统未提供热点名称"); return; }
                        if (trial != 0) {
                            if (Build.VERSION.SDK_INT >= 36) line("系统返回的配置频段/信道=" + config.getChannels() + "（配置值，不代表硬件实际发射信道）");
                            main.postDelayed(() -> { if (running && generation == id) finishProbe("固定频段热点存续上限"); }, 12000);
                            scanBeforeConnect(id, config);
                        } else if (detailedRequested) scanBeforeConnect(id, config);
                        else connect(id, config);
                    }
                    catch (RuntimeException e) { finishProbe("配置或请求失败：" + e.getClass().getSimpleName()); }
                }
                @Override public void onStopped() {
                    pendingHotspot = false;
                    if (running && generation == id) finishProbe("系统停止热点");
                    else if (!isFinishing()) start.setEnabled(true);
                }
                @Override public void onFailed(int reason) {
                    pendingHotspot = false;
                    if (running && generation == id) finishProbe("H1 失败，热点错误码=" + reason);
                    else if (!isFinishing()) start.setEnabled(true);
                }
            };
            if (trial == 0) {
                wifi.startLocalOnlyHotspot(callback, main);
            } else if (Build.VERSION.SDK_INT >= 36) {
                SparseIntArray channels = new SparseIntArray();
                channels.put(trial == 1 ? SoftApConfiguration.BAND_2GHZ : SoftApConfiguration.BAND_5GHZ, 0);
                SoftApConfiguration config = new SoftApConfiguration.Builder().setChannels(channels).build();
                line("申请指定频段本地热点（自动信道，仅扫描）");
                wifi.startLocalOnlyHotspotWithConfiguration(config, getMainExecutor(), callback);
            } else {
                pendingHotspot = false;
                finishProbe("系统版本不支持频段配置");
            }
        } catch (RuntimeException e) {
            pendingHotspot = false;
            finishProbe("热点请求异常：" + e.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("deprecation")
    private boolean scanSnapshot(String stage) {
        if (!detailedRequested || ownSsid == null) return false;
        try {
            boolean observedFresh = false;
            boolean observedFreshTargetBand = false;
            boolean foundOwn = false;
            boolean foundOwnFresh = false;
            for (ScanResult entry : wifi.getScanResults()) {
                boolean fresh = entry.timestamp >= hotspotReady * 1000L;
                observedFresh |= fresh;
                boolean inTargetBand = trial == 0
                        || (trial == 1 && entry.frequency >= 2400 && entry.frequency <= 2500)
                        || (trial == 2 && entry.frequency >= 4900 && entry.frequency < 5925);
                observedFreshTargetBand |= fresh && inTargetBand;
                if (ownSsid.equals(entry.SSID)) {
                    foundOwn = true;
                    foundOwnFresh |= fresh;
                }
            }
            // Only booleans; never log nearby names, MAC addresses, credentials or position.
            line(stage + "：热点启动后有新扫描样本=" + observedFresh
                    + "，目标频段有新样本=" + observedFreshTargetBand
                    + "，临时热点同名匹配=" + foundOwn + "，新样本同名匹配=" + foundOwnFresh);
            return observedFreshTargetBand || foundOwnFresh;
        } catch (RuntimeException e) {
            line(stage + "：扫描结果不可读：" + e.getClass().getSimpleName());
            return false;
        }
    }

    private void releaseScanReceiver() {
        if (scanReceiver == null) return;
        try { unregisterReceiver(scanReceiver); } catch (RuntimeException ignored) {}
        scanReceiver = null;
    }

    @SuppressWarnings("deprecation")
    private void scanBeforeConnect(long id, SoftApConfiguration config) {
        scanSnapshot("S0 缓存");
        scanReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!running || generation != id || scanReceiver != this) return;
                if (!WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) return;
                boolean updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false);
                line("S1 扫描结果广播 updated=" + updated + "（也可能来自系统其他扫描）");
                boolean valid = scanSnapshot("S1");
                if (!updated || !valid) {
                    line("S1 本次广播未提供足够的新鲜扫描证据，继续等待至扫描时限");
                    return;
                }
                releaseScanReceiver();
                afterScan(id, config, true);
            }
        };
        IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(scanReceiver, filter, Context.RECEIVER_EXPORTED);
            else registerReceiver(scanReceiver, filter);
            boolean accepted = wifi.startScan();
            line("S0 主动扫描请求 accepted=" + accepted + "（false 可能是系统节流或模式限制）");
            if (!accepted) line("S0 未受理，仍短时观察系统扫描缓存；不反复请求扫描");
        } catch (RuntimeException e) {
            line("S0 扫描请求异常：" + e.getClass().getSimpleName());
            releaseScanReceiver();
            finishProbe("增强诊断扫描未能启动，请检查权限及 Wi-Fi 状态");
            return;
        }
        main.postDelayed(() -> {
            if (!running || generation != id || scanReceiver == null) return;
            line("S1 到达 10 秒观察时限");
            boolean valid = scanSnapshot("S1 超时缓存");
            releaseScanReceiver();
            afterScan(id, config, valid);
        }, 10000);
    }

    private void afterScan(long id, SoftApConfiguration config, boolean valid) {
        if (!running || generation != id) return;
        if (trial != 0) {
            finishProbe(valid
                    ? "指定频段可见性实验结束（有新鲜样本），未发起网络连接"
                    : "指定频段实验不确定：未观察到目标频段新鲜样本，不能判定自身不可见");
            return;
        }
        if (!valid) line("扫描结果不确定；下面单独检验正常连接请求");
        try { connect(id, config); }
        catch (RuntimeException e) { finishProbe("连接请求异常：" + e.getClass().getSimpleName()); }
    }

    @SuppressWarnings("deprecation")
    private void connect(long id, SoftApConfiguration config) {
        String ssid = config.getSsid();
        String key = config.getPassphrase();
        if (ssid == null || ssid.isEmpty()) { finishProbe("热点名称不可用"); return; }
        if (trial != 0) { finishProbe("指定频段扫描模式禁止连接"); return; }
        // Request an exact SSID probe through the normal hidden-network discovery option.
        // This is a hint, not a way to override hardware or framework filtering.
        WifiNetworkSpecifier.Builder spec = new WifiNetworkSpecifier.Builder().setSsid(ssid).setIsHiddenSsid(true);
        line("H2 定向扫描：真实临时热点名称的精确探测提示（不输出名称）");
        int security = config.getSecurityType();
        if (security == SoftApConfiguration.SECURITY_TYPE_WPA2_PSK ||
                security == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE_TRANSITION) {
            if (key == null) { finishProbe("热点凭据不可用"); return; }
            spec.setWpa2Passphrase(key);
        } else if (security == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) {
            if (key == null) { finishProbe("热点凭据不可用"); return; }
            spec.setWpa3Passphrase(key);
        } else {
            finishProbe("热点安全类型未纳入实验，不请求连接");
            return;
        }
        // The temporary hotspot credentials remain in memory; no SSID or key is logged.
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec.build()).build();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) {
                main.post(() -> {
                    if (!running || generation != id || observedAvailable) return;
                    observedAvailable = true;
                    line("H3：系统报告匹配网络可用（应用级，不代表全局 Wi-Fi 或 ADB 可用）");
                    main.postDelayed(() -> {
                        if (running && generation == id) {
                            reportConnection();
                            finishProbe("观察结束");
                        }
                    }, 3000);
                });
            }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
                final boolean wifiTransport = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                main.post(() -> {
                    if (running && generation == id) line("网络回调 Wi-Fi transport=" + wifiTransport);
                });
            }
            @Override public void onUnavailable() {
                main.post(() -> {
                    if (running && generation == id) {
                        line("H3 onUnavailable，连接等待 " + (SystemClock.elapsedRealtime() - requestStarted) + " ms");
                        scanSnapshot("S2 连接结束后的扫描缓存");
                        finishProbe("H3 未成立：用户拒绝、网络不可达、超时或设备限制（无法单凭回调区分）");
                    }
                });
            }
            @Override public void onLost(Network n) {
                main.post(() -> { if (running && generation == id) finishProbe("匹配网络丢失"); });
            }
        };
        requestStarted = SystemClock.elapsedRealtime();
        connectivity.requestNetwork(request, networkCallback, 45000);
        line("H2：已提交正常连接请求；如有系统弹窗请确认。");
    }

    @SuppressWarnings("deprecation")
    private void reportConnection() {
        try {
            WifiInfo info = wifi.getConnectionInfo();
            line("应用可见 WifiInfo 有有效 networkId=" + (info != null && info.getNetworkId() >= 0));
            Network active = connectivity.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : connectivity.getNetworkCapabilities(active);
            line("应用默认网络为 Wi-Fi=" + (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)));
            line("注意：WifiInfo 可能是应用特定视图或被脱敏，尚未验证系统 ADB。");
        } catch (RuntimeException e) {
            line("连接视图不可读取：" + e.getClass().getSimpleName());
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (running && requestStarted > 0) line("连接期间窗口焦点=" + focused + "（不能据此认定系统确认窗）");
    }

    private void finishProbe(String result) {
        if (!running) return;
        running = false;
        releaseScanReceiver();
        ownSsid = null;
        ++generation;
        if (networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); }
            catch (RuntimeException ignored) {}
            networkCallback = null;
        }
        if (reservation != null) {
            try { reservation.close(); } catch (RuntimeException ignored) {}
            reservation = null;
        }
        line("结束：" + result);
        line(pendingHotspot ? "等待尚未完成的热点请求回调，收到后立即关闭。" : "已释放本次网络请求及热点预约。");
        stop.setEnabled(false);
        detailed.setEnabled(true);
        trialPicker.setEnabled(true);
        start.setEnabled(!pendingHotspot);
    }

    @Override protected void onDestroy() {
        finishProbe("关闭实验程序");
        super.onDestroy();
    }
}
