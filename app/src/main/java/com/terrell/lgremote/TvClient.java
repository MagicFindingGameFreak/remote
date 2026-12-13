package com.terrell.lgremote;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** Talks to an LG webOS TV over its SSAP websocket API (same protocol as LG's own ThinQ app). */
public class TvClient {
    public interface Listener { void onStatus(String text, boolean connected); }

    private static final String PREFS_IP = "ip", PREFS_MAC = "mac", PREFS_KEY = "key_";

    private final SharedPreferences prefs;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = insecureClient();
    private final Map<String, Consumer<JSONObject>> pending = new HashMap<>();
    private WebSocket main, input;
    private int nextId = 1;
    private boolean signed = true, triedPlainWs, connecting, connected;
    private int generation; // ignores callbacks from sockets we already dropped

    public TvClient(SharedPreferences prefs, Listener listener) {
        this.prefs = prefs;
        this.listener = listener;
    }

    public String ip() { return prefs.getString(PREFS_IP, ""); }
    public boolean isConnected() { return connected; }

    public void setIp(String ip) {
        prefs.edit().putString(PREFS_IP, ip.trim()).apply();
        disconnect();
        connect();
    }

    // ---- connection ----

    public synchronized void connect() {
        if (connected || connecting || ip().isEmpty()) return;
        connecting = true;
        triedPlainWs = false;
        status("Connecting to " + ip() + "…", false);
        open("wss://" + ip() + ":3001"); // newer firmware (C4) wants wss; old TVs only have ws:3000
    }

    public synchronized void disconnect() {
        generation++;
        if (main != null) main.close(1000, null);
        if (input != null) input.close(1000, null);
        main = input = null;
        connected = connecting = false;
        pending.clear();
    }

    private void open(String url) {
        final int gen = ++generation;
        main = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response r) {
                synchronized (TvClient.this) { if (gen == generation) sendRegister(); }
            }
            @Override public void onMessage(WebSocket ws, String text) {
                synchronized (TvClient.this) { if (gen == generation) handle(text); }
            }
            @Override public void onFailure(WebSocket ws, Throwable t, Response r) {
                synchronized (TvClient.this) {
                    if (gen != generation) return;
                    if (!connected && !triedPlainWs) {
                        triedPlainWs = true;
                        open("ws://" + ip() + ":3000");
                        return;
                    }
                    connected = connecting = false;
                    status("Can't reach TV at " + ip() + ". Is it on and on the same Wi-Fi?", false);
                }
            }
            @Override public void onClosed(WebSocket ws, int code, String reason) {
                synchronized (TvClient.this) {
                    if (gen != generation) return;
                    connected = connecting = false;
                    status("Disconnected", false);
                }
            }
        });
    }

    private void sendRegister() {
        try {
            JSONObject payload = registrationPayload(signed);
            String key = prefs.getString(PREFS_KEY + ip(), null);
            if (key != null) payload.put("client-key", key);
            main.send(new JSONObject().put("type", "register").put("id", "register_0")
                    .put("payload", payload).toString());
        } catch (JSONException e) { throw new RuntimeException(e); }
    }

    private void handle(String text) {
        try {
            JSONObject msg = new JSONObject(text);
            String id = msg.optString("id"), type = msg.optString("type");
            JSONObject payload = msg.optJSONObject("payload");
            if (payload == null) payload = new JSONObject();

            if (id.equals("register_0")) {
                if (type.equals("error") && signed) { signed = false; sendRegister(); return; } // newer firmware rejects the signed manifest
                if (type.equals("error")) { status("TV refused pairing: " + msg.optString("error"), false); return; }
                if ("PROMPT".equals(payload.optString("pairingType"))) { status("Accept the prompt on your TV", false); return; }
                if (type.equals("registered")) {
                    String key = payload.optString("client-key", "");
                    if (!key.isEmpty()) prefs.edit().putString(PREFS_KEY + ip(), key).apply();
                    connected = true;
                    connecting = false;
                    status("Connected to " + ip(), true);
                    openInputSocket();
                    request("com.webos.service.connectionmanager/getinfo", null, this::saveMac);
                }
                return;
            }
            Consumer<JSONObject> cb = pending.remove(id);
            if (cb != null) cb.accept(payload);
            if (type.equals("error")) status("TV error: " + msg.optString("error"), connected);
        } catch (JSONException ignored) { }
    }

    private void openInputSocket() {
        request("com.webos.service.networkinput/getPointerInputSocket", null, p -> {
            String path = p.optString("socketPath", "");
            if (path.isEmpty()) return;
            final int gen = generation;
            input = http.newWebSocket(new Request.Builder().url(path).build(), new WebSocketListener() {
                @Override public void onFailure(WebSocket ws, Throwable t, Response r) {
                    synchronized (TvClient.this) { if (gen == generation) input = null; }
                }
            });
        });
    }

    private void saveMac(JSONObject info) {
        for (String k : new String[]{"wiredInfo", "wifiInfo"}) {
            JSONObject i = info.optJSONObject(k);
            String mac = i == null ? "" : i.optString("macAddress", "");
            if (mac.matches("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")) {
                prefs.edit().putString(PREFS_MAC, mac).apply();
                return; // wired first: it's the one Wake-on-LAN uses when the TV is cabled
            }
        }
    }

    // ---- commands ----

    public synchronized void request(String uri, JSONObject payload, Consumer<JSONObject> cb) {
        if (main == null || !connected) { status("Not connected. Tap TV setup.", false); connect(); return; }
        String id = "req_" + nextId++;
        if (cb != null) pending.put(id, cb);
        try {
            JSONObject m = new JSONObject().put("id", id).put("type", "request").put("uri", "ssap://" + uri);
            if (payload != null) m.put("payload", payload);
            main.send(m.toString());
        } catch (JSONException e) { throw new RuntimeException(e); }
    }

    /** Remote-control key, e.g. UP, ENTER, VOLUMEUP, HOME. */
    public synchronized void button(String name) {
        if (input == null) {
            if (connected) openInputSocket();
            else connect();
            status(connected ? "Reconnecting buttons…" : "Not connected. Tap TV setup.", connected);
            return;
        }
        input.send("type:button\nname:" + name + "\n\n");
    }

    public void launch(String appId) {
        try { request("system.launcher/launch", new JSONObject().put("id", appId), null); }
        catch (JSONException e) { throw new RuntimeException(e); }
    }

    /** Off if connected; otherwise Wake-on-LAN, then reconnect once the TV is up. */
    public void power() {
        if (connected) { request("system/turnOff", null, null); return; }
        String mac = prefs.getString(PREFS_MAC, "");
        if (mac.isEmpty()) { status("Connect once while the TV is on so the app can learn how to wake it.", false); return; }
        status("Turning TV on…", false);
        new Thread(() -> {
            byte[] pkt = magicPacket(mac);
            try (DatagramSocket s = new DatagramSocket()) {
                s.setBroadcast(true);
                for (int i = 0; i < 3; i++) {
                    s.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName("255.255.255.255"), 9));
                    s.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(ip()), 9));
                }
            } catch (Exception e) { status("Wake failed: " + e.getMessage(), false); return; }
            for (int delay : new int[]{3000, 6000, 10000}) ui.postDelayed(this::connect, delay);
        }).start();
    }

    // ---- discovery ----

    /** Finds an LG TV on the Wi-Fi via SSDP. Blocking; call off the main thread. Returns IP or null. */
    public static String discover() {
        String search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                + "ST: urn:lge-com:service:webos-second-screen:1\r\n\r\n";
        byte[] out = search.getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(4000);
            s.send(new DatagramPacket(out, out.length, InetAddress.getByName("239.255.255.250"), 1900));
            byte[] buf = new byte[2048];
            while (true) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                String reply = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                if (reply.toLowerCase().contains("webos-second-screen")) return p.getAddress().getHostAddress();
            }
        } catch (SocketTimeoutException e) {
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- helpers ----

    private void status(String text, boolean ok) { ui.post(() -> listener.onStatus(text, ok)); }

    static byte[] magicPacket(String mac) {
        String hex = mac.replaceAll("[:-]", "");
        byte[] m = new byte[6];
        for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        byte[] p = new byte[102];
        for (int i = 0; i < 6; i++) p[i] = (byte) 0xFF;
        for (int i = 6; i < 102; i++) p[i] = m[(i - 6) % 6];
        return p;
    }

    static JSONObject registrationPayload(boolean signed) throws JSONException {
        JSONObject payload = new JSONObject(REGISTRATION_PAYLOAD);
        if (signed) return payload;
        JSONObject manifest = payload.getJSONObject("manifest");
        manifest.remove("signatures");
        TreeSet<String> perms = new TreeSet<>();
        JSONArray a = manifest.getJSONArray("permissions");
        JSONArray b = manifest.getJSONObject("signed").getJSONArray("permissions");
        for (int i = 0; i < a.length(); i++) perms.add(a.getString(i));
        for (int i = 0; i < b.length(); i++) perms.add(b.getString(i));
        manifest.remove("signed");
        manifest.put("permissions", new JSONArray(perms));
        return payload;
    }

    /** The TV uses a self-signed certificate, so trust it. Only ever used to talk to the TV on your LAN. */
    private static OkHttpClient insecureClient() {
        try {
            X509TrustManager tm = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
                @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{tm}, new SecureRandom());
            return new OkHttpClient.Builder()
                    .sslSocketFactory(ssl.getSocketFactory(), tm)
                    .hostnameVerifier((h, s) -> true)
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS) // pairing prompt can wait a long time
                    .pingInterval(20, TimeUnit.SECONDS)
                    .build();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // Registration manifest used by every open-source webOS client (from aiowebostv).
    private static final String REGISTRATION_PAYLOAD = """
        {"forcePairing":false,"pairingType":"PROMPT","manifest":{"appVersion":"1.1","manifestVersion":1,
        "permissions":["LAUNCH","LAUNCH_WEBAPP","APP_TO_APP","CLOSE","TEST_OPEN","TEST_PROTECTED","CONTROL_AUDIO",
        "CONTROL_DISPLAY","CONTROL_INPUT_JOYSTICK","CONTROL_INPUT_MEDIA_RECORDING","CONTROL_INPUT_MEDIA_PLAYBACK",
        "CONTROL_INPUT_TV","CONTROL_POWER","CONTROL_TV_SCREEN","READ_APP_STATUS","READ_CURRENT_CHANNEL",
        "READ_INPUT_DEVICE_LIST","READ_NETWORK_STATE","READ_RUNNING_APPS","READ_TV_CHANNEL_LIST",
        "WRITE_NOTIFICATION_TOAST","READ_POWER_STATE","READ_COUNTRY_INFO","CONTROL_INPUT_TEXT",
        "CONTROL_MOUSE_AND_KEYBOARD","READ_INSTALLED_APPS","READ_SETTINGS"],
        "signatures":[{"signatureVersion":1,"signature":"eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbmctY2VydCIsInNpZ25hdHVyZVZlcnNpb24iOjF9.hrVRgjCwXVvE2OOSpDZ58hR+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5iDzNhMBWRyaMOv5zWSrthlf7G128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4RlL48eb3lLKqTt2xKHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4OO2A27Pq1n50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlpuAx/ECMeIZYDh6RMqaFM2DXzdKX9NmmyqzJ3o/0lkk/N97gfVRLW5hA29yeAwaCViZNCP8iC9aO0q9fQojoa7NQnAtw=="}],
        "signed":{"appId":"com.lge.test","created":"20140509","vendorId":"com.lge","serial":"2f930e2d2cfe083771f68e4fe7bb07",
        "localizedAppNames":{"":"LG Remote App","ko-KR":"리모컨 앱","zxx-XX":"ЛГ Rэмotэ AПП"},"localizedVendorNames":{"":"LG Electronics"},
        "permissions":["TEST_SECURE","CONTROL_INPUT_TEXT","CONTROL_MOUSE_AND_KEYBOARD","READ_INSTALLED_APPS",
        "READ_LGE_SDX","READ_NOTIFICATIONS","SEARCH","WRITE_SETTINGS","WRITE_NOTIFICATION_ALERT","CONTROL_POWER",
        "READ_CURRENT_CHANNEL","READ_RUNNING_APPS","READ_UPDATE_INFO","UPDATE_FROM_REMOTE_APP",
        "READ_LGE_TV_INPUT_EVENTS","READ_TV_CURRENT_TIME"]}}}
        """;
}
