package com.aurum.remote;

import android.app.Activity;
import android.bluetooth.*;
import android.content.SharedPreferences;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.jcraft.jsch.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class MainActivity extends Activity {
    static final String[] LINKS = {"Wi-Fi", "Data Cable (USB)", "Bluetooth", "SSH"};
    static final String[] THEMES = {"Gold", "Ocean", "Light"};
    static final int[][] COLORS = {{0xFF0B0907, 0xFFFAF6EE, 0xFFF59E0B}, {0xFF06131A, 0xFFE8F5FA, 0xFF22D3EE}, {0xFFF7F5F0, 0xFF1A1712, 0xFF9A6200}};
    static final int PORT = 47801;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private LinearLayout box;
    private String target = "";
    private int screen = 0, job = 0;
    private Closeable link;
    private Session ssh;
    private BufferedReader in;
    private Writer out;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("aurum", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 1);
        choose();
    }

    // ---------- screens ----------
    private int color(int i) { return COLORS[prefs.getInt("theme", 0)][i]; }

    private void page(int id, String title) {
        screen = id;
        job++;
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 96, 48, 48);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(color(0));
        scroll.addView(box);
        setContentView(scroll);
        text(title, 24, color(2));
    }

    private TextView text(String s, int size, int colour) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(colour);
        v.setPadding(0, 16, 0, 16);
        box.addView(v);
        return v;
    }

    private void button(String s, Runnable action) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(color(0));
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color(2)));
        b.setOnClickListener(v -> action.run());
        box.addView(b);
    }

    private int linkType() { return prefs.getInt("link", 0); }

    private void choose() {
        close();
        page(0, "Choose device");
        for (int i = 0; i < LINKS.length; i++) {
            final int n = i;
            button((n == linkType() ? "● " : "○ ") + LINKS[n], () -> { prefs.edit().putInt("link", n).apply(); choose(); });
        }
        button("Scan", this::scan);
        button("Settings", this::settings);
    }

    private void scan() {
        page(1, "Devices: " + LINKS[linkType()]);
        final int mine = job;
        TextView status = text("Scanning…", 16, color(1));
        button("Back", this::choose);
        io.execute(() -> {
            Map<String, String> found = new LinkedHashMap<>();
            try {
                if (linkType() == 0) discover(found);
                else if (linkType() == 1) found.put("PC on USB cable", "127.0.0.1");
                else if (linkType() == 2) {
                    for (BluetoothDevice d : BluetoothAdapter.getDefaultAdapter().getBondedDevices()) found.put(d.getName(), d.getAddress());
                } else if (!prefs.getString("sshHost", "").isEmpty()) found.put(prefs.getString("sshHost", ""), prefs.getString("sshHost", ""));
            } catch (Exception e) { found.clear(); }
            ui.post(() -> {
                if (mine != job) return;
                if (found.isEmpty()) { unavailable("No device found"); return; }
                status.setText("Tap your device");
                for (Map.Entry<String, String> e : found.entrySet()) button(e.getKey(), () -> { target = e.getValue(); connect(); });
            });
        });
    }

    private void connect() {
        page(1, "Connecting…");
        final int mine = job;
        button("Cancel", () -> { close(); choose(); });
        io.execute(() -> {
            try {
                String name = open();
                ui.post(() -> { if (mine == job) home(name); });
            } catch (Exception e) {
                close();
                ui.post(() -> { if (mine == job) unavailable(String.valueOf(e.getMessage())); });
            }
        });
    }

    private void unavailable(String why) {
        page(2, "Device Not Available");
        text(why, 16, color(1));
        button("Retry", () -> { if (target.isEmpty()) scan(); else connect(); });
        button("Switch Connection", () -> { target = ""; choose(); });
    }

    private void home(String name) {
        page(3, "Aurum Remote");
        TextView status = text("Connected: " + name + " (" + LINKS[linkType()] + ")", 16, color(1));
        button("Start", () -> io.execute(() -> {
            try {
                String reply = ask("START");
                ui.post(() -> status.setText(reply));
            } catch (Exception e) {
                close();
                ui.post(() -> unavailable("Connection lost"));
            }
        }));
        button("Settings", this::settings);
        button("Theme: " + THEMES[prefs.getInt("theme", 0)], () -> {
            prefs.edit().putInt("theme", (prefs.getInt("theme", 0) + 1) % THEMES.length).apply();
            home(name);
        });
        button("Connections", () -> { target = ""; choose(); });
    }

    private void settings() {
        page(4, "Settings");
        String[][] fields = {{"token", "API key / pairing token"}, {"host", "Wi-Fi IP (empty = auto)"}, {"sshHost", "SSH host"},
                {"sshPort", "SSH port (22)"}, {"sshUser", "SSH user"}, {"sshPass", "SSH password"}};
        List<EditText> edits = new ArrayList<>();
        for (String[] f : fields) {
            text(f[1], 14, color(1));
            EditText e = new EditText(this);
            e.setSingleLine();
            if (f[0].equals("token") || f[0].equals("sshPass")) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            e.setText(prefs.getString(f[0], ""));
            e.setTextColor(color(1));
            box.addView(e);
            edits.add(e);
        }
        button("Theme: " + THEMES[prefs.getInt("theme", 0)], () -> {
            save(fields, edits);
            prefs.edit().putInt("theme", (prefs.getInt("theme", 0) + 1) % THEMES.length).apply();
            settings();
        });
        button("Save", () -> { save(fields, edits); target = ""; choose(); });
    }

    private void save(String[][] fields, List<EditText> edits) {
        SharedPreferences.Editor ed = prefs.edit();
        for (int i = 0; i < fields.length; i++) ed.putString(fields[i][0], edits.get(i).getText().toString().trim());
        ed.apply();
    }

    @Override public void onBackPressed() { if (screen == 0 || screen == 3) super.onBackPressed(); else { target = ""; choose(); } }

    @Override protected void onDestroy() { close(); super.onDestroy(); }

    // ---------- connection ----------
    private void discover(Map<String, String> found) throws Exception {
        String manual = prefs.getString("host", "");
        if (!manual.isEmpty()) { found.put(manual, manual); return; }
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(2500);
            byte[] q = "AURUM?".getBytes();
            s.send(new DatagramPacket(q, q.length, InetAddress.getByName("255.255.255.255"), 47800));
            try {
                while (found.size() < 20) {
                    DatagramPacket p = new DatagramPacket(new byte[256], 256);
                    s.receive(p);
                    String reply = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    if (reply.startsWith("AURUM ")) found.put(reply.substring(6), p.getAddress().getHostAddress());
                }
            } catch (SocketTimeoutException done) { }
        }
    }

    /** Opens the chosen link and proves both sides know the token. Returns the host name. */
    private String open() throws Exception {
        String token = prefs.getString("token", "");
        if (token.isEmpty()) throw new IOException("Set the pairing token in Settings");
        InputStream is;
        OutputStream os;
        if (linkType() == 2) {
            BluetoothSocket b = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(target)
                    .createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"));
            link = b;
            b.connect();
            is = b.getInputStream();
            os = b.getOutputStream();
        } else {
            String host = target;
            int port = PORT;
            if (linkType() == 3) { port = tunnel(); host = "127.0.0.1"; }
            Socket s = new Socket();
            link = s;
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setSoTimeout(8000);
            is = s.getInputStream();
            os = s.getOutputStream();
        }
        in = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        out = new OutputStreamWriter(os, "UTF-8");
        String hello = in.readLine();
        if (hello == null || !hello.startsWith("NONCE ")) throw new IOException("Handshake failed");
        String reply = ask("AUTH " + hmac(token, hello.substring(6)));
        if (!reply.startsWith("OK ")) throw new IOException("Handshake rejected: check the token");
        return reply.substring(3);
    }

    private String ask(String line) throws IOException {
        out.write(line + "\n");
        out.flush();
        String reply = in.readLine();
        if (reply == null) throw new IOException("Disconnected");
        return reply;
    }

    private static String hmac(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA256"));
        StringBuilder sb = new StringBuilder();
        for (byte b : mac.doFinal(data.getBytes("UTF-8"))) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private int tunnel() throws Exception {
        JSch jsch = new JSch();
        // remember the server's key the first time, refuse if it later changes
        jsch.setHostKeyRepository(new HostKeyRepository() {
            public int check(String host, byte[] key) {
                String seen = android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP);
                String old = prefs.getString("key:" + host, null);
                if (old == null) prefs.edit().putString("key:" + host, seen).apply();
                return old == null || old.equals(seen) ? OK : CHANGED;
            }
            public void add(HostKey k, UserInfo u) { }
            public void remove(String h, String t) { }
            public void remove(String h, String t, byte[] k) { }
            public String getKnownHostsRepositoryID() { return "prefs"; }
            public HostKey[] getHostKey() { return new HostKey[0]; }
            public HostKey[] getHostKey(String h, String t) { return new HostKey[0]; }
        });
        int port = Integer.parseInt(prefs.getString("sshPort", "").isEmpty() ? "22" : prefs.getString("sshPort", ""));
        ssh = jsch.getSession(prefs.getString("sshUser", ""), target, port);
        ssh.setPassword(prefs.getString("sshPass", ""));
        ssh.setConfig("StrictHostKeyChecking", "yes");
        ssh.connect(8000);
        return ssh.setPortForwardingL(0, "127.0.0.1", PORT);
    }

    private void close() {
        try { if (link != null) link.close(); } catch (IOException ignored) { }
        if (ssh != null) ssh.disconnect();
        link = null;
        ssh = null;
    }
}
