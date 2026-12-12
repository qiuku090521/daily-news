package com.qiku.pods;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 7;
    private static final long SCAN_MS = 30000;
    private static final UUID UUID_BAS = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_BATTERY = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothLeScanner leScanner;
    private boolean scanning;

    private TextView tvModel, tvL, tvR, tvC, tvStatus, tvRaw;
    private LinearLayout othersBox, podsCard;

    private int gattPending;
    private int gattOk;
    private boolean hasPodsData;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null) {
            tvStatus.setText("这台手机没有蓝牙");
            return;
        }

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM);
        } else {
            startScan();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startScan();
            } else {
                tvStatus.setText("没有定位权限，安卓不允许扫描蓝牙广播");
            }
        }
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#F5F5F7"));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(28));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("电量");
        title.setTextSize(24);
        title.setTextColor(Color.parseColor("#1C1C1E"));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        tvModel = new TextView(this);
        tvModel.setTextSize(12);
        tvModel.setTextColor(Color.parseColor("#8E8E93"));
        tvModel.setText("正在寻找耳机");
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(4);
        root.addView(tvModel, mlp);

        // AirPods 卡片
        podsCard = new LinearLayout(this);
        podsCard.setOrientation(LinearLayout.HORIZONTAL);
        podsCard.setPadding(dp(10), dp(18), dp(10), dp(18));
        podsCard.setBackground(cardBg());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        root.addView(podsCard, clp);

        tvL = addColumn(podsCard, "左耳");
        tvR = addColumn(podsCard, "右耳");
        tvC = addColumn(podsCard, "充电仓");

        // 其他设备
        TextView otherTitle = new TextView(this);
        otherTitle.setText("其他耳机");
        otherTitle.setTextSize(13);
        otherTitle.setTextColor(Color.parseColor("#8E8E93"));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(22);
        olp.leftMargin = dp(4);
        root.addView(otherTitle, olp);

        othersBox = new LinearLayout(this);
        othersBox.setOrientation(LinearLayout.VERTICAL);
        othersBox.setPadding(dp(16), dp(6), dp(16), dp(6));
        othersBox.setBackground(cardBg());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(8);
        root.addView(othersBox, blp);

        addOtherRow("正在读取…", -2);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(Color.parseColor("#8E8E93"));
        tvStatus.setGravity(Gravity.CENTER);
        tvStatus.setText("扫描中，请把耳机盖打开放在手机旁边");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(20);
        root.addView(tvStatus, slp);

        TextView refresh = new TextView(this);
        refresh.setText("重新扫描");
        refresh.setTextSize(14);
        refresh.setTextColor(Color.WHITE);
        refresh.setGravity(Gravity.CENTER);
        refresh.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#0A84FF"));
        bg.setCornerRadius(dp(20));
        refresh.setBackground(bg);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(14);
        rlp.gravity = Gravity.CENTER_HORIZONTAL;
        refresh.setOnClickListener(v -> {
            if (!scanning) {
                clearOthers();
                addOtherRow("正在读取…", -2);
                startScan();
            }
        });
        root.addView(refresh, rlp);

        tvRaw = new TextView(this);
        tvRaw.setTextSize(9);
        tvRaw.setTextColor(Color.parseColor("#C7C7CC"));
        tvRaw.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(16);
        root.addView(tvRaw, wlp);

        setContentView(scroll);
    }

    private TextView addColumn(LinearLayout parent, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(12);
        name.setTextColor(Color.parseColor("#8E8E93"));
        name.setGravity(Gravity.CENTER);
        col.addView(name);

        TextView value = new TextView(this);
        value.setText("--");
        value.setTextSize(26);
        value.setTextColor(Color.parseColor("#1C1C1E"));
        value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(6);
        col.addView(value, vlp);

        parent.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return value;
    }

    private void startScan() {
        if (adapter == null) return;
        if (!adapter.isEnabled()) {
            tvStatus.setText("蓝牙没开");
            return;
        }
        leScanner = adapter.getBluetoothLeScanner();
        if (leScanner == null) {
            tvStatus.setText("这台手机不支持低功耗蓝牙扫描");
            return;
        }
        scanning = true;
        tvStatus.setText("扫描中，请把耳机盖打开放在手机旁边");

        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        try {
            leScanner.startScan(null, settings, scanCallback);
        } catch (Exception e) {
            scanning = false;
            tvStatus.setText("扫描启动失败，检查定位开关是否打开");
            return;
        }
        ui.postDelayed(this::stopScan, SCAN_MS);
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        try {
            if (leScanner != null) leScanner.stopScan(scanCallback);
        } catch (Exception ignored) {
        }
        readOthers();
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            ScanRecord rec = result.getScanRecord();
            if (rec == null) return;
            byte[] data = null;
            try {
                SparseArray<byte[]> all = rec.getManufacturerSpecificData();
                if (all != null) data = all.get(76);
            } catch (Throwable ignored) {
            }
            if (data == null || data.length < 10) return;
            if ((data[0] & 0xFF) != 0x07) return;

            int model = ((data[3] & 0xFF) << 8) | (data[4] & 0xFF);
            int status = data[5] & 0xFF;
            int batt = data[6] & 0xFF;
            int caseB = data[7] & 0xFF;

            boolean leftAdvertising = (status & 0x20) != 0;
            boolean swap = (status & 0x40) != 0;
            int low = batt & 0x0F;
            int high = (batt >> 4) & 0x0F;
            int primary = swap ? high : low;
            int other = swap ? low : high;

            int l = leftAdvertising ? primary : other;
            int r = leftAdvertising ? other : primary;
            int c1 = caseB & 0x0F;
            int c2 = (caseB >> 4) & 0x0F;
            int c = c1 != 0 ? c1 : c2;

            final int fl = l, fr = r, fc = c, fm = model;
            final String raw = String.format("model %04X  status %02X  batt %02X  case %02X",
                    model, status, batt, caseB);

            ui.post(() -> {
                hasPodsData = true;
                tvModel.setText(modelName(fm));
                tvL.setText(pct(fl));
                tvR.setText(pct(fr));
                tvC.setText(pct(fc));
                tvRaw.setText(raw);
                tvStatus.setText("已读取，数值按 10% 一档");
                ui.removeCallbacksAndMessages(null);
                ui.postDelayed(MainActivity.this::stopScan, 1200);
            });
        }
    };

    private void readOthers() {
        if (adapter == null) return;
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.A2DP) {
                        List<BluetoothDevice> list = ((BluetoothA2dp) proxy).getConnectedDevices();
                        clearOthers();
                        if (list == null || list.isEmpty()) {
                            addOtherRow("没有已连接的蓝牙耳机", -2);
                        } else {
                            gattOk = 0;
                            gattPending = list.size();
                            for (BluetoothDevice d : list) readGatt(d);
                        }
                        adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                }
            }, BluetoothProfile.A2DP);
        } catch (Exception e) {
            clearOthers();
            addOtherRow("读取失败", -2);
        }
    }

    private void readGatt(final BluetoothDevice device) {
        final String name;
        try {
            name = device.getName() == null ? "未知设备" : device.getName();
        } catch (Exception e) {
            return;
        }
        final BluetoothGatt[] holder = new BluetoothGatt[1];
        final boolean[] finished = new boolean[1];

        BluetoothGattCallback cb = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    done(-1);
                }
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt g, int status) {
                BluetoothGattService s = g.getService(UUID_BAS);
                if (s == null) {
                    done(-1);
                    return;
                }
                BluetoothGattCharacteristic c = s.getCharacteristic(UUID_BATTERY);
                if (c == null) {
                    done(-1);
                    return;
                }
                g.readCharacteristic(c);
            }

            @Override
            public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                int v = -1;
                if (status == BluetoothGatt.GATT_SUCCESS && c.getValue() != null && c.getValue().length > 0) {
                    v = c.getValue()[0] & 0xFF;
                }
                done(v);
            }

            private void done(final int value) {
                if (finished[0]) return;
                finished[0] = true;
                try {
                    if (holder[0] != null) holder[0].close();
                } catch (Exception ignored) {
                }
                ui.post(() -> {
                    if (value >= 0) {
                        gattOk++;
                        addOtherRow(name, value);
                    }
                    gattPending--;
                    if (gattPending <= 0 && gattOk == 0) {
                        addOtherRow("没有其他支持电量显示的耳机", -2);
                        if (!hasPodsData) {
                            tvStatus.setText("耳机没上报电量，开盖后点重新扫描");
                        }
                    }
                });
            }
        };

        try {
            holder[0] = device.connectGatt(this, false, cb, BluetoothDevice.TRANSPORT_LE);
            ui.postDelayed(() -> {
                if (!finished[0]) {
                    finished[0] = true;
                    try {
                        if (holder[0] != null) holder[0].close();
                    } catch (Exception ignored) {
                    }
                    ui.post(() -> {
                        gattPending--;
                        if (gattPending <= 0 && gattOk == 0) {
                            addOtherRow("没有其他支持电量显示的耳机", -2);
                            if (!hasPodsData) {
                                tvStatus.setText("耳机没上报电量，开盖后点重新扫描");
                            }
                        }
                    });
                }
            }, 7000);
        } catch (Exception e) {
            addOtherRow(name, -1);
        }
    }

    private void clearOthers() {
        othersBox.removeAllViews();
    }

    private void addOtherRow(String name, int value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        TextView n = new TextView(this);
        n.setText(name);
        n.setTextSize(15);
        n.setTextColor(Color.parseColor("#1C1C1E"));
        row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        if (value == -2) {
            v.setText("");
        } else if (value < 0) {
            v.setText("不支持");
            v.setTextColor(Color.parseColor("#C7C7CC"));
        } else {
            v.setText(value + "%");
            v.setTextColor(value <= 20 ? Color.parseColor("#FF3B30") : Color.parseColor("#1C1C1E"));
        }
        v.setTextSize(16);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(v);

        othersBox.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private boolean isAppleAudio(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        return n.contains("airpods") || n.contains("beats") || n.contains("powerbeats");
    }

    private String pct(int nibble) {
        if (nibble < 0 || nibble > 10) return "--";
        return (nibble * 10) + "%";
    }

    private String modelName(int model) {
        switch (model) {
            case 0x0E20: return "AirPods Pro";
            case 0x1420: return "AirPods Pro 2";
            case 0x2420: return "AirPods Pro 2 (USB-C)";
            case 0x0220: return "AirPods 1";
            case 0x0F20: return "AirPods 2";
            case 0x1320: return "AirPods 3";
            case 0x0A20: return "AirPods Max";
            default: return String.format("AirPods (0x%04X)", model);
        }
    }

    private GradientDrawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(16));
        return g;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (scanning) stopScan();
    }
}