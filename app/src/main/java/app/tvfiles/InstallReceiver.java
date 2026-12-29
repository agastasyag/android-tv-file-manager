package app.tvfiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** Result of a PackageInstaller session commit: asks the user to confirm, then reports success or failure. */
public class InstallReceiver extends BroadcastReceiver {
    static final String EXTRA_PKG = "pkg";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String pkg = intent.getStringExtra(EXTRA_PKG);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @SuppressWarnings("deprecation") Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);   // typed overload is API 33+
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { ctx.startActivity(confirm); return; } catch (RuntimeException e) {
                    deliver(ctx, PackageInstaller.STATUS_FAILURE, "Couldn't show the install prompt: " + e.getMessage(), pkg);
                    return;
                }
            }
        }
        if (status == PackageInstaller.STATUS_SUCCESS && pkg != null) InstalledStore.add(ctx, pkg);
        deliver(ctx, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), pkg);
    }

    private static void deliver(Context ctx, int status, String msg, String pkg) {
        ApkActivity a = ApkActivity.current();
        if (a != null) { a.onInstallResult(status, msg, pkg); return; }
        Toast.makeText(ctx, status == PackageInstaller.STATUS_SUCCESS ? "Installed " + pkg : "Install failed: " + msg, Toast.LENGTH_LONG).show();
    }
}
