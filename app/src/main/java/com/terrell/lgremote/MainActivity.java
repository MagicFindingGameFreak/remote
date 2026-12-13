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
import android.widget.TextView;

public class MainActivity extends Activity {
    private TvClient tv;
    private TextView status;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.main);
        status = findViewById(R.id.status);
        tv = new TvClient(getSharedPreferences("tv", MODE_PRIVATE), (text, ok) -> {
            status.setText(text);
            status.setTextColor(ok ? 0xFF4ADE80 : 0xFFB0B6C0);
        });
        wire(findViewById(android.R.id.content));
        findViewById(R.id.power).setOnClickListener(v -> { buzz(v); tv.power(); });
        findViewById(R.id.setup).setOnClickListener(v -> showSetup());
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
        EditText field = new EditText(this);
        field.setHint("e.g. 192.168.1.50");
        field.setInputType(InputType.TYPE_CLASS_PHONE);
        field.setText(tv.ip());
        new AlertDialog.Builder(this)
                .setTitle("TV setup")
                .setMessage("Turn the TV on and make sure your phone is on the same Wi-Fi. "
                        + "Find the TV's IP in TV Settings > General > Network > Wi-Fi (or Wired) > Advanced. "
                        + "The first time, accept the prompt that appears on the TV.")
                .setView(field)
                .setPositiveButton("Connect", (d, w) -> {
                    String ip = field.getText().toString().trim();
                    if (!ip.isEmpty()) tv.setIp(ip);
                })
                .setNeutralButton("Find automatically", (d, w) -> autoDiscover())
                .setNegativeButton("Cancel", null)
                .show();
    }
}
