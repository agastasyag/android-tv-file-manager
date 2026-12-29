package app.tvfiles;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Shows what an APK is (name, package, version, icon - read with getPackageArchiveInfo) and installs it through a
 * PackageInstaller session. Android always asks the user to confirm on the TV; nothing installs silently.
 */
public class ApkActivity extends Activity {
    static final String EXTRA_PATH = "path";
    private static final String ADB_ALLOW = "adb shell appops set app.tvfiles REQUEST_INSTALL_PACKAGES allow";

    private static WeakReference<ApkActivity> current = new WeakReference<>(null);

    static ApkActivity current() { return current.get(); }

    private File apk;
    private String pkg;
    private boolean installing, blocked;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ImageView icon;
    private TextView label, pkgView, details, warning, status, btnInstall, btnAllow, btnOpenApp, btnCancel;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_apk);
        icon = findViewById(R.id.icon);
        label = findViewById(R.id.label);
        pkgView = findViewById(R.id.pkg);
        details = findViewById(R.id.details);
        warning = findViewById(R.id.warning);
        status = findViewById(R.id.status);
        progress = findViewById(R.id.progress);
        btnInstall = findViewById(R.id.btnInstall);
        btnAllow = findViewById(R.id.btnAllow);
        btnOpenApp = findViewById(R.id.btnOpenApp);
        btnCancel = findViewById(R.id.btnCancel);

        apk = new File(getIntent().getStringExtra(EXTRA_PATH));
        label.setText(apk.getName());
        pkgView.setText("Reading\u2026");
        btnInstall.setOnClickListener(v -> install());
        btnAllow.setOnClickListener(v -> openAllowSettings());
        btnCancel.setOnClickListener(v -> finish());
        btnOpenApp.setOnClickListener(v -> openApp());
        btnCancel.requestFocus();
        new Thread(this::inspect, "apk-info").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = new WeakReference<>(this);
        if (pkg != null && !installing && !blocked) updateAllowState();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (current.get() == this) current = new WeakReference<>(null);
    }

    // ---------------------------------------------------------------- inspect

    private void inspect() {
        PackageManager pm = getPackageManager();
        PackageInfo pi = null;
        try { pi = pm.getPackageArchiveInfo(apk.getPath(), 0); } catch (RuntimeException ignored) { }
        if (pi == null || pi.applicationInfo == null) {
            main.post(() -> {
                pkgView.setText("Not an installable APK");
                details.setText("Android can't read this file as an app package. It may be damaged, not fully downloaded, "
                        + "or a split bundle (.apks/.xapk) that needs its own installer.");
            });
            return;
        }
        ApplicationInfo ai = pi.applicationInfo;
        ai.sourceDir = apk.getPath();
        ai.publicSourceDir = apk.getPath();
        CharSequence name = ai.loadLabel(pm);
        Drawable ic = ai.loadIcon(pm);
        String installed = null;
        long installedCode = -1;
        try {
            PackageInfo cur = pm.getPackageInfo(pi.packageName, 0);
            installed = cur.versionName;
            installedCode = cur.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException ignored) { }
        String abiProblem = abiProblem();
        final PackageInfo fpi = pi;
        final String finstalled = installed;
        final long finstalledCode = installedCode;
        main.post(() -> {
            if (isDestroyed()) return;
            pkg = fpi.packageName;
            label.setText(name);
            icon.setImageDrawable(ic);
            pkgView.setText(fpi.packageName);
            StringBuilder d = new StringBuilder();
            d.append("Version ").append(fpi.versionName == null ? "?" : fpi.versionName).append(" (").append(fpi.getLongVersionCode()).append(")");
            d.append("  ·  ").append(Formatter.formatShortFileSize(this, apk.length()));
            d.append("  ·  needs Android ").append(androidVersion(ai.minSdkVersion)).append('+');
            if (finstalled != null) {
                d.append("\nInstalled now: version ").append(finstalled).append(" (").append(finstalledCode).append(")");
                if (finstalledCode == fpi.getLongVersionCode()) d.append(" \u2014 same version, will reinstall");
                else if (finstalledCode > fpi.getLongVersionCode()) d.append(" \u2014 newer than this file");
                else d.append(" \u2014 this is an update");
            }
            d.append("\nFile: ").append(apk.getPath());
            details.setText(d);
            String warn = null;
            if (ai.minSdkVersion > Build.VERSION.SDK_INT) {
                warn = "This app needs Android " + androidVersion(ai.minSdkVersion) + " or newer; this TV runs Android " + Build.VERSION.RELEASE + ".";
                blocked = true;
            } else if (abiProblem != null) {
                warn = abiProblem;
                blocked = true;
            } else if (finstalledCode > fpi.getLongVersionCode()) {
                warn = "A newer version is already installed. Android won't downgrade it.";
            }
            if (warn != null) { warning.setText(warn); warning.setVisibility(View.VISIBLE); }
            if (!blocked) updateAllowState();
        });
    }

    /** An APK whose native code is only for CPUs this TV can't run (e.g. arm64-only on a 32-bit TV) can't install. */
    private String abiProblem() {
        Set<String> abis = new HashSet<>();
        try (ZipFile z = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.startsWith("lib/") && n.endsWith(".so")) {
                    int s = n.indexOf('/', 4);
                    if (s > 4) abis.add(n.substring(4, s));
                }
            }
        } catch (IOException e) {
            return null;
        }
        if (abis.isEmpty()) return null;
        for (String a : Build.SUPPORTED_ABIS) if (abis.contains(a)) return null;
        return "This APK only has native code for " + String.join(", ", abis) + ". This TV runs "
                + String.join(", ", Arrays.asList(Build.SUPPORTED_ABIS)) + " apps, so Android will refuse it. Look for an armeabi-v7a or universal APK.";
    }

    private static String androidVersion(int sdk) {
        String[] names = {"?", "1.0", "1.1", "1.5", "1.6", "2.0", "2.0.1", "2.1", "2.2", "2.3", "2.3.3", "3.0", "3.1", "3.2", "4.0", "4.0.3",
                "4.1", "4.2", "4.3", "4.4", "4.4W", "5.0", "5.1", "6", "7", "7.1", "8", "8.1", "9", "10", "11", "12", "12L", "13", "14", "15", "16"};
        return sdk > 0 && sdk < names.length ? names[sdk] : "API " + sdk;
    }

    // ---------------------------------------------------------------- permission to install

    private void updateAllowState() {
        boolean can = getPackageManager().canRequestPackageInstalls();
        btnInstall.setEnabled(can);
        btnAllow.setVisibility(can ? View.GONE : View.VISIBLE);
        if (can) {
            if (status.getVisibility() == View.VISIBLE && "allow".equals(status.getTag())) status.setVisibility(View.GONE);
            btnInstall.requestFocus();
        } else {
            status.setTag("allow");
            status.setVisibility(View.VISIBLE);
            status.setText("First time only: allow File Manager to install apps (Settings \u203A Install unknown apps). "
                    + "You still approve every install on the TV.");
            btnAllow.requestFocus();
        }
    }

    private void openAllowSettings() {
        Intent[] tries = {
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                new Intent(Settings.ACTION_SECURITY_SETTINGS),
        };
        for (Intent i : tries) {
            try { startActivity(i); return; } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
        Ui.message(this, "No settings screen found", "Allow it from a computer instead:\n\n" + ADB_ALLOW);
    }

    // ---------------------------------------------------------------- install

    private void install() {
        if (installing || pkg == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) { updateAllowState(); return; }
        installing = true;
        btnInstall.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        status.setTag(null);
        status.setVisibility(View.VISIBLE);
        status.setText("Preparing\u2026");
        btnCancel.requestFocus();
        final long len = apk.length();
        new Thread(() -> {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(pkg);
            params.setSize(len);
            int id = -1;
            try {
                id = installer.createSession(params);
                try (PackageInstaller.Session s = installer.openSession(id)) {
                    try (OutputStream out = s.openWrite("base.apk", 0, len); InputStream in = new FileInputStream(apk)) {
                        byte[] buf = new byte[256 * 1024];
                        long done = 0;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            done += n;
                            final int p = (int) (done * 1000 / Math.max(1, len));
                            main.post(() -> progress.setProgress(p));
                        }
                        s.fsync(out);
                    }
                    Intent cb = new Intent(this, InstallReceiver.class).putExtra(InstallReceiver.EXTRA_PKG, pkg);
                    PendingIntent pi = PendingIntent.getBroadcast(this, id, cb,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(pi.getIntentSender());
                }
                main.post(() -> status.setText("Waiting for you to confirm on the TV\u2026"));
            } catch (IOException | RuntimeException e) {
                if (id >= 0) try { installer.abandonSession(id); } catch (RuntimeException ignored) { }
                final String msg = e.getMessage();
                main.post(() -> onInstallResult(PackageInstaller.STATUS_FAILURE, msg, pkg));
            }
        }, "apk-install").start();
    }

    void onInstallResult(int code, String msg, String forPkg) {
        if (forPkg != null && pkg != null && !forPkg.equals(pkg)) return;
        installing = false;
        progress.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        if (code == PackageInstaller.STATUS_SUCCESS) {
            status.setTextColor(getColor(R.color.ok));
            status.setText("Installed. It's in your app list now; File Manager keeps it under \u201cInstalled from here\u201d.");
            btnInstall.setVisibility(View.GONE);
            btnAllow.setVisibility(View.GONE);
            btnCancel.setText("Done");
            if (launchIntent() != null) { btnOpenApp.setVisibility(View.VISIBLE); btnOpenApp.requestFocus(); }
            else btnCancel.requestFocus();
            return;
        }
        status.setTextColor(getColor(R.color.danger));
        String why;
        switch (code) {
            case PackageInstaller.STATUS_FAILURE_ABORTED: why = "Cancelled."; status.setTextColor(getColor(R.color.text_dim)); break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED: why = "Blocked by the TV's settings or policy."; break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT: why = "Conflicts with an installed app (different signature, or a newer version). Uninstall that one first."; break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: why = "Not compatible with this TV (Android version or CPU type)."; break;
            case PackageInstaller.STATUS_FAILURE_INVALID: why = "The APK is invalid or damaged."; break;
            case PackageInstaller.STATUS_FAILURE_STORAGE: why = "Not enough storage on the TV."; break;
            default: why = "Install failed.";
        }
        status.setText(why + (msg != null && code != PackageInstaller.STATUS_FAILURE_ABORTED ? "\n" + msg : ""));
        btnInstall.setEnabled(true);
        btnInstall.setText("Try again");
        btnInstall.requestFocus();
    }

    private Intent launchIntent() {
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : pm.getLaunchIntentForPackage(pkg);
    }

    private void openApp() {
        Intent i = launchIntent();
        if (i == null) return;
        try { startActivity(i); finish(); } catch (ActivityNotFoundException e) { Ui.toast(this, "Can't open it from here"); }
    }
}
