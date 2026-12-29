package app.tvfiles;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Undoable delete: items are renamed into a hidden ".tvfiles-trash" folder at the root of their own volume
 * (instant, no copying), next to a small ".origin" file holding the original path for Restore.
 */
final class Trash {
    static final String DIR = ".tvfiles-trash";
    private static final String ORIGIN = ".origin";

    private Trash() {}

    static void moveToTrash(List<Volumes.Vol> vols, List<File> files) throws IOException {
        for (File f : files) {
            Volumes.Vol v = Volumes.of(vols, f);
            if (v == null) throw new IOException("\"" + f.getName() + "\" is not on a storage volume");
            File dir = new File(v.root, DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create the trash folder on " + v.label);
            String id = System.currentTimeMillis() + "_" + f.getName();
            File target = FileOps.unique(dir, id);
            File origin = new File(dir, target.getName() + ORIGIN);
            try (FileOutputStream o = new FileOutputStream(origin)) {
                o.write(f.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            }
            if (!f.renameTo(target)) {
                origin.delete();
                throw new IOException("Can't move \"" + f.getName() + "\" to the trash (read-only drive?). Use Delete permanently.");
            }
        }
    }

    static List<Entry> list(List<Volumes.Vol> vols) {
        List<Entry> out = new ArrayList<>();
        for (Volumes.Vol v : vols) {
            File[] kids = new File(v.root, DIR).listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.getName().endsWith(ORIGIN)) continue;
                Entry e = new Entry(k);
                e.origin = readOrigin(k);
                out.add(e);
            }
        }
        out.sort((a, b) -> Long.compare(trashedAt(b), trashedAt(a)));
        return out;
    }

    static String displayName(Entry e) {
        String n = e.name;
        int u = n.indexOf('_');
        return u > 0 ? n.substring(u + 1) : n;
    }

    static long trashedAt(Entry e) {
        int u = e.name.indexOf('_');
        try { return u > 0 ? Long.parseLong(e.name.substring(0, u)) : e.modified; } catch (NumberFormatException x) { return e.modified; }
    }

    private static String readOrigin(File item) {
        try {
            return new String(Files.readAllBytes(new File(item.getParentFile(), item.getName() + ORIGIN).toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** Puts the item back where it was; returns where it ended up. */
    static File restore(Entry e) throws IOException {
        if (e.origin == null) throw new IOException("Original location unknown");
        File orig = new File(e.origin);
        File parent = orig.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File target = orig.exists() ? FileOps.unique(parent, orig.getName()) : orig;
        if (!e.file.renameTo(target)) throw new IOException("Can't restore \"" + displayName(e) + "\"");
        new File(e.file.getParentFile(), e.file.getName() + ORIGIN).delete();
        e.file.getParentFile().delete();   // only succeeds once the trash folder is empty
        return target;
    }

    static void purge(FileOps ops, List<Entry> entries) throws IOException {
        List<File> files = new ArrayList<>();
        for (Entry e : entries) files.add(e.file);
        ops.delete(files);
        java.util.Set<File> dirs = new java.util.HashSet<>();
        for (Entry e : entries) {
            new File(e.file.getParentFile(), e.file.getName() + ORIGIN).delete();
            dirs.add(e.file.getParentFile());
        }
        // Leave no empty .tvfiles-trash folder behind (File.delete only removes an empty folder).
        for (File d : dirs) if (d != null && DIR.equals(d.getName())) d.delete();
    }
}
