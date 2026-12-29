package app.tvfiles;

import android.content.Context;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Mounted storage volumes: internal storage first, then USB drives / SD cards. */
final class Volumes {
    static final class Vol {
        final String label;
        final File root;
        final boolean removable;
        final boolean readOnly;
        long total, free;

        Vol(String label, File root, boolean removable, boolean readOnly) {
            this.label = label;
            this.root = root;
            this.removable = removable;
            this.readOnly = readOnly;
        }

        void stat() {
            try {
                StatFs s = new StatFs(root.getPath());
                total = s.getTotalBytes();
                free = s.getAvailableBytes();
            } catch (IllegalArgumentException e) {
                total = free = 0;
            }
        }
    }

    private Volumes() {}

    static List<Vol> list(Context ctx) {
        List<Vol> out = new ArrayList<>();
        StorageManager sm = ctx.getSystemService(StorageManager.class);
        for (StorageVolume v : sm.getStorageVolumes()) {
            String state = v.getState();
            boolean ro = Environment.MEDIA_MOUNTED_READ_ONLY.equals(state);
            if (!Environment.MEDIA_MOUNTED.equals(state) && !ro) continue;
            File dir = v.getDirectory();
            if (dir == null) continue;
            String label = v.isPrimary() ? "Internal storage" : v.getDescription(ctx);
            Vol vol = new Vol(label, dir, v.isRemovable(), ro);
            vol.stat();
            if (v.isPrimary()) out.add(0, vol); else out.add(vol);
        }
        if (out.isEmpty()) {
            Vol vol = new Vol("Internal storage", Environment.getExternalStorageDirectory(), false, false);
            vol.stat();
            out.add(vol);
        }
        return out;
    }

    /** The volume whose root contains {@code f}, or null. */
    static Vol of(List<Vol> vols, File f) {
        String p = f.getAbsolutePath();
        Vol best = null;
        for (Vol v : vols) {
            String r = v.root.getAbsolutePath();
            if ((p.equals(r) || p.startsWith(r + "/")) && (best == null || r.length() > best.root.getAbsolutePath().length())) best = v;
        }
        return best;
    }
}
