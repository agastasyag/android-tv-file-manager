package app.tvfiles;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Apps installed through File Manager, with Open / Uninstall. */
public class InstalledActivity extends Activity {
    private LinearLayout rows;
    private String focusPkg;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_installed);
        rows = findViewById(R.id.rows);
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
    }

    private void build() {
        rows.removeAllViews();
        PackageManager pm = getPackageManager();
        View toFocus = null;
        for (Map.Entry<String, Long> e : InstalledStore.all(this)) {
            String pkg = e.getKey();
            View row = LayoutInflater.from(this).inflate(R.layout.app_row, rows, false);
            ImageView icon = row.findViewById(R.id.icon);
            TextView name = row.findViewById(R.id.name), detail = row.findViewById(R.id.detail);
            String when = DateUtils.getRelativeTimeSpanString(e.getValue()).toString();
            PackageInfo pi = null;
            try { pi = pm.getPackageInfo(pkg, 0); } catch (PackageManager.NameNotFoundException ignored) { }
            if (pi != null) {
                name.setText(pi.applicationInfo.loadLabel(pm));
                icon.setImageDrawable(pi.applicationInfo.loadIcon(pm));
                detail.setText(pkg + "  ·  version " + pi.versionName + "  ·  installed " + when);
            } else {
                name.setText(pkg);
                icon.setImageResource(R.drawable.ic_apk);
                icon.setColorFilter(getColor(R.color.text_faint));
                detail.setText("No longer installed  ·  installed " + when);
            }
            final boolean present = pi != null;
            final String label = name.getText().toString();
            row.setOnClickListener(v -> options(pkg, label, present));
            rows.addView(row);
            if (pkg.equals(focusPkg) || toFocus == null) toFocus = row;
        }
        if (rows.getChildCount() == 0) {
            TextView t = new TextView(this);
            t.setText("Nothing yet. Open an .apk file in File Manager (from storage, a USB drive or your phone) to install it.");
            t.setTextColor(getColor(R.color.text_faint));
            t.setTextSize(15);
            t.setPadding(16, 16, 16, 16);
            rows.addView(t);
        } else {
            toFocus.requestFocus();
        }
    }

    private void options(String pkg, String label, boolean present) {
        focusPkg = pkg;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (present) {
            labels.add("Open");
            actions.add(() -> open(pkg));
            labels.add("Uninstall");
            actions.add(() -> {
                try { startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg))); }
                catch (ActivityNotFoundException e) { Ui.toast(this, "Use Settings \u203A Apps to uninstall it"); }
            });
        }
        labels.add("Remove from this list");
        actions.add(() -> { InstalledStore.remove(this, pkg); build(); });
        Ui.builder(this).setTitle(label).setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run()).show();
    }

    private void open(String pkg) {
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) { Ui.toast(this, "This app has no screen to open"); return; }
        startActivity(i);
    }
}
