package app.tvfiles;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * "Receive from phone": runs WebServer while this screen is in the foreground. Leaving the screen
 * (Back, Home, screen off) stops it; so do 10 minutes without any request.
 */
public class ReceiveActivity extends Activity implements WebServer.Events {
    static final String EXTRA_DEST = "dest";
    private static final int PORT = 8765;
    private static final long IDLE_MS = 10 * 60 * 1000;
    private static final int REQ_DEST = 1;

    private SharedPreferences prefs;
    private File dest;
    private WebServer server;
    private String token, pin;
    private InetAddress addr;
    private int port;
    private boolean idleStopped;

    private ImageView qr;
    private TextView urlView, pinView, stateView, destView, btnStart;
    private View dot;
    private LinearLayout received;
    private final Map<String, View> uploading = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (server != null && server.isRunning() && server.activeUploads.get() == 0
                    && System.currentTimeMillis() - server.lastActivity > IDLE_MS) {
                idleStopped = true;
                stopServer();
                showStopped("Stopped after 10 minutes without activity.");
                return;
            }
            main.postDelayed(this, 15_000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_receive);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        qr = findViewById(R.id.qr);
        urlView = findViewById(R.id.url);
        pinView = findViewById(R.id.pin);
        stateView = findViewById(R.id.state);
        destView = findViewById(R.id.dest);
        dot = findViewById(R.id.dot);
        btnStart = findViewById(R.id.btnStart);
        received = findViewById(R.id.received);

        String d = getIntent().getStringExtra(EXTRA_DEST);
        if (d == null) d = prefs.getString("recvDest", null);
        File df = d == null ? null : new File(d);
        dest = df != null && df.isDirectory() ? df : Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (getIntent().getStringExtra(EXTRA_DEST) != null) prefs.edit().putString("recvDest", dest.getAbsolutePath()).apply();
        showDest();

        findViewById(R.id.btnDest).setOnClickListener(v -> startActivityForResult(
                new Intent(this, FolderPickerActivity.class).putExtra(MainActivity.EXTRA_START, dest.getAbsolutePath())
                        .putExtra(MainActivity.EXTRA_TITLE, "Save phone files here"), REQ_DEST));
        findViewById(R.id.btnOpen).setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)
                .putExtra(MainActivity.EXTRA_START, dest.getAbsolutePath()).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)));
        findViewById(R.id.btnPin).setOnClickListener(v -> {
            if (server != null) { server.rotateSecrets(); token = server.token; pin = server.pin; showSecrets(); }
            else { token = null; pin = null; }
            Ui.toast(this, "New PIN and code. Phones that were connected must scan again.");
        });
        btnStart.setOnClickListener(v -> { idleStopped = false; startServer(); findViewById(R.id.btnDest).requestFocus(); });
        findViewById(R.id.btnDest).requestFocus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Keep the screen on while waiting: the TV's screensaver would otherwise stop the server by hiding this screen.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!idleStopped) startServer();
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopServer();
        if (!idleStopped) showStopped("Stopped: this screen was left.");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DEST && res == RESULT_OK && data != null) {
            String p = data.getStringExtra(MainActivity.EXTRA_RESULT);
            if (p != null) {
                dest = new File(p);
                prefs.edit().putString("recvDest", p).apply();
                if (server != null) server.dest = dest;
                showDest();
            }
        }
    }

    private void showDest() {
        String nice = dest.getAbsolutePath().replaceFirst("^/storage/emulated/0", "Internal storage");
        destView.setText("Saving to:  " + nice);
    }

    // ---------------------------------------------------------------- server

    private void startServer() {
        if (server != null && server.isRunning()) return;
        addr = lanAddress();
        if (addr == null) {
            showStopped("The TV isn't on a local network. Connect it to Wi-Fi or Ethernet, then press Start again.");
            return;
        }
        server = new WebServer(this, addr, dest, this);
        if (token != null) server.setSecrets(token, pin);
        try {
            port = server.start(PORT);
        } catch (IOException e) {
            server = null;
            showStopped("Couldn't start: " + e.getMessage());
            return;
        }
        token = server.token;
        pin = server.pin;
        showSecrets();
        dot.setAlpha(1f);
        btnStart.setVisibility(View.GONE);
        stateView.setText("Ready. Stops when you leave this screen or after 10 minutes without activity.");
        main.removeCallbacks(idleCheck);
        main.postDelayed(idleCheck, 15_000);
    }

    private void stopServer() {
        main.removeCallbacks(idleCheck);
        if (server != null) server.stop();
        server = null;
    }

    private void showStopped(String why) {
        dot.setAlpha(0.2f);
        stateView.setText(why);
        qr.setImageBitmap(null);
        qr.setAlpha(0.1f);
        urlView.setText("Not running");
        pinView.setText("\u2014");
        btnStart.setVisibility(View.VISIBLE);
        btnStart.requestFocus();
    }

    private void showSecrets() {
        String base = "http://" + addr.getHostAddress() + (port == 80 ? "" : ":" + port);
        urlView.setText(base.substring("http://".length()));
        pinView.setText(pin.substring(0, 3) + " " + pin.substring(3));
        qr.setAlpha(1f);
        qr.setImageBitmap(qrBitmap(base + "/?t=" + token));
    }

    private static Bitmap qrBitmap(String text) {
        Qr q = Qr.encode(text);
        int border = 2, n = q.size + border * 2;
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.WHITE);
        for (int y = 0; y < q.size; y++)
            for (int x = 0; x < q.size; x++)
                if (q.modules[y][x]) b.setPixel(x + border, y + border, Color.BLACK);
        // Scale up with nearest-neighbour so modules stay crisp (ImageView would blur a tiny bitmap).
        int scale = Math.max(1, 520 / n);
        return Bitmap.createScaledBitmap(b, n * scale, n * scale, false);
    }

    /** The TV's private IPv4 address on Wi-Fi or Ethernet, or null. */
    private InetAddress lanAddress() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network active = cm.getActiveNetwork();
        InetAddress a = lanAddress(cm, active);
        if (a != null) return a;
        for (Network n : cm.getAllNetworks()) {
            a = lanAddress(cm, n);
            if (a != null) return a;
        }
        return null;
    }

    private static InetAddress lanAddress(ConnectivityManager cm, Network n) {
        if (n == null) return null;
        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
        LinkProperties lp = cm.getLinkProperties(n);
        if (nc == null || lp == null) return null;
        if (!nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null;
        for (LinkAddress la : lp.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a;
        }
        return null;
    }

    // ---------------------------------------------------------------- events (server threads)

    @Override
    public void onUploadProgress(String name, long done, long total) {
        main.post(() -> {
            View row = uploading.get(name);
            if (row == null) {
                row = addRow(name, null);
                uploading.put(name, row);
            }
            ProgressBar bar = row.findViewById(R.id.bar);
            bar.setVisibility(View.VISIBLE);
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            setSub(row, "Receiving\u2026 " + Formatter.formatShortFileSize(this, done) + " of " + Formatter.formatShortFileSize(this, total));
            stateView.setText("Receiving " + name);
        });
    }

    @Override
    public void onUploadDone(String name, File file) {
        main.post(() -> {
            View row = uploading.remove(name);
            if (row == null) row = addRow(file.getName(), file);
            bindDone(row, file);
            stateView.setText("Saved " + file.getName());
        });
    }

    @Override
    public void onUploadFailed(String name, String why) {
        main.post(() -> {
            View row = uploading.remove(name);
            if (row == null) row = addRow(name, null);
            row.findViewById(R.id.bar).setVisibility(View.GONE);
            setSub(row, "Not saved: " + why);
        });
    }

    @Override
    public void onPaired(String ip) {
        main.post(() -> stateView.setText("Phone connected (" + ip + "). Waiting for files\u2026"));
    }

    @Override
    public void onSecretsRotated() {
        main.post(() -> {
            if (server == null) return;
            token = server.token;
            pin = server.pin;
            showSecrets();
            stateView.setText("Too many wrong PINs: made a new PIN and code.");
        });
    }

    private View addRow(String name, File file) {
        findViewById(R.id.receivedEmpty).setVisibility(View.GONE);
        View row = LayoutInflater.from(this).inflate(R.layout.place_item, received, false);
        ((TextView) row.findViewById(R.id.label)).setText(name);
        ImageView icon = row.findViewById(R.id.icon);
        int kind = Kinds.of(name);
        icon.setImageResource(Kinds.icon(kind));
        icon.setColorFilter(getColor(Kinds.tint(kind)));
        received.addView(row, 1);    // newest first (index 0 is the hidden "nothing yet" text)
        return row;
    }

    private void bindDone(View row, File file) {
        ((TextView) row.findViewById(R.id.label)).setText(file.getName());
        row.findViewById(R.id.bar).setVisibility(View.GONE);
        boolean apk = Kinds.of(file.getName()) == Kinds.APK;
        setSub(row, Formatter.formatShortFileSize(this, file.length()) + "  ·  " + (apk ? "OK to install" : Kinds.of(file.getName()) == Kinds.IMAGE ? "OK to view" : "OK to show in folder"));
        row.setOnClickListener(v -> {
            if (apk) startActivity(new Intent(this, ApkActivity.class).putExtra(ApkActivity.EXTRA_PATH, file.getAbsolutePath()));
            else if (Kinds.of(file.getName()) == Kinds.IMAGE)
                startActivity(new Intent(this, ImageViewerActivity.class).putExtra(ImageViewerActivity.EXTRA_PATH, file.getAbsolutePath()));
            else startActivity(new Intent(this, MainActivity.class).putExtra(MainActivity.EXTRA_START, file.getParent())
                        .putExtra(MainActivity.EXTRA_FOCUS, file.getName()).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        });
    }

    private static void setSub(View row, String text) {
        TextView sub = row.findViewById(R.id.sub);
        sub.setVisibility(View.VISIBLE);
        sub.setText(text);
    }
}
