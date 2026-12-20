package com.terrell.lgremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private TvClient tv;
    private TextView status;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.main);
        // Android 15 draws apps under the status bar; pad the screen so the top row stays tappable.
        findViewById(R.id.root).setOnApplyWindowInsetsListener((v, in) -> {
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                    in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in.consumeSystemWindowInsets();
        });
        status = findViewById(R.id.status);
        tv = new TvClient(getSharedPreferences("tv", MODE_PRIVATE), (text, ok) -> {
            status.setText(text);
            status.setTextColor(ok ? 0xFF4ADE80 : 0xFFB0B6C0);
        });
        wire(findViewById(android.R.id.content));
        findViewById(R.id.power).setOnClickListener(v -> { buzz(v); tv.power(); });
        findViewById(R.id.setup).setOnClickListener(v -> showSetup());
        ((TouchpadView) findViewById(R.id.touchpad)).setTv(tv);
        findViewById(R.id.tab_dpad).setOnClickListener(v -> showTouchpad(false));
        findViewById(R.id.tab_touch).setOnClickListener(v -> showTouchpad(true));
        showTouchpad(getSharedPreferences("tv", MODE_PRIVATE).getBoolean("touchpad", false));
    }

    @Override protected void onStart() {
        super.onStart();
        if (tv.ip().isEmpty()) autoDiscover(); else tv.connect();
    }

    @Override protected void onStop() {
        super.onStop();
        tv.disconnect();
    }

    /** Hooks every tagged button: "k:NAME" sends a remote key, "a:appId" launches an app. */
    private void wire(View v) {
        if (v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) wire(g.getChildAt(i));
        } else if (v.getTag() instanceof String tag && tag.length() > 2) {
            String arg = tag.substring(2);
            if (tag.startsWith("k:")) v.setOnClickListener(x -> { buzz(x); tv.button(arg); });
            else if (tag.startsWith("a:")) v.setOnClickListener(x -> { buzz(x); tv.launch(arg); });
        }
    }

    private void showTouchpad(boolean on) {
        findViewById(R.id.touchpad).setVisibility(on ? View.VISIBLE : View.GONE);
        findViewById(R.id.dpad).setVisibility(on ? View.GONE : View.VISIBLE);
        findViewById(R.id.tab_touch).setSelected(on);
        findViewById(R.id.tab_dpad).setSelected(!on);
        getSharedPreferences("tv", MODE_PRIVATE).edit().putBoolean("touchpad", on).apply();
    }

    private void buzz(View v) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); }

    // Phone volume buttons drive the TV while the app is open.
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP) { tv.button("VOLUMEUP"); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { tv.button("VOLUMEDOWN"); return true; }
        return super.onKeyDown(code, e);
    }

    private void autoDiscover() {
        status.setText("Looking for your LG TV on Wi-Fi…");
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = wifi.createMulticastLock("lgremote");
        lock.acquire();
        new Thread(() -> {
            String ip = TvClient.discover();
            lock.release();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (ip != null) tv.setIp(ip);
                else { status.setText("TV not found automatically."); showSetup(); }
            });
        }).start();
    }

    private void showSetup() {
        EditText ipField = new EditText(this);
        ipField.setHint("TV IP, e.g. 192.168.1.50");
        ipField.setInputType(InputType.TYPE_CLASS_PHONE);
        ipField.setText(tv.ip());
        EditText macField = new EditText(this);
        macField.setHint("TV MAC, e.g. A8:23:FE:12:34:56");
        macField.setText(tv.mac());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 0, 48, 0);
        box.addView(ipField);
        box.addView(macField);
        new AlertDialog.Builder(this)
                .setTitle("TV setup")
                .setMessage("Turn the TV on and make sure your phone is on the same Wi-Fi. "
                        + "Find the IP and MAC in TV Settings > General > Network > Wi-Fi (or Wired) > Advanced. "
                        + "The MAC is filled in automatically after the first connection; it's what lets the app turn the TV on. "
                        + "The first time, accept the prompt that appears on the TV.")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String mac = macField.getText().toString().trim();
                    if (!mac.isEmpty() && !mac.equals(tv.mac()) && !tv.setMac(mac))
                        status.setText("That MAC doesn't look right. Use the form A8:23:FE:12:34:56.");
                    String ip = ipField.getText().toString().trim();
                    if (!ip.isEmpty() && !ip.equals(tv.ip())) tv.setIp(ip);
                })
                .setNeutralButton("Find automatically", (d, w) -> autoDiscover())
                .setNegativeButton("Cancel", null)
                .show();
    }
}
