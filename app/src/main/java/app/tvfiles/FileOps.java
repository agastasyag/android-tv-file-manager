package app.tvfiles;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Copy / move / delete with byte-level progress and cancel. Run off the UI thread. */
final class FileOps {
    interface Progress {
        void update(String current, long bytesDone, long bytesTotal, int filesDone, int filesTotal);
    }

    static final class CancelledException extends IOException {
        CancelledException() { super("Cancelled"); }
    }

    final AtomicBoolean cancel = new AtomicBoolean();
    private final Progress progress;
    private long bytesDone, bytesTotal;
    private int filesDone, filesTotal;
    private final byte[] buf = new byte[256 * 1024];

    FileOps(Progress progress) { this.progress = progress; }

    // ---- public operations ----

    void copy(List<File> sources, File destDir) throws IOException {
        for (File s : sources) checkNotInside(s, destDir);
        count(sources);
        for (File s : sources) {
            File target = unique(destDir, s.getName());
            copyRec(s, target);
        }
    }

    void move(List<File> sources, File destDir) throws IOException {
        for (File s : sources) checkNotInside(s, destDir);
        filesTotal = sources.size();
        for (File s : sources) {
            check();
            File parent = s.getParentFile();
            if (parent != null && parent.getAbsolutePath().equals(destDir.getAbsolutePath())) { filesDone++; continue; }
            File target = unique(destDir, s.getName());
            report(s.getName());
            if (s.renameTo(target)) { filesDone++; continue; }
            // Different volume (internal <-> USB): copy, then delete the original only once the copy is complete.
            FileOps sub = new FileOps(progress);
            sub.cancel.set(false);
            linkCancel(sub);
            sub.count(java.util.Collections.singletonList(s));
            sub.copyRec(s, target);
            sub.deleteRec(s);
            filesDone++;
        }
        report("");
    }

    void delete(List<File> sources) throws IOException {
        filesTotal = sources.size();
        for (File s : sources) {
            check();
            report(s.getName());
            deleteRec(s);
            filesDone++;
        }
    }

    // ---- helpers ----

    private FileOps parentForCancel;

    private void linkCancel(FileOps child) { child.parentForCancel = this; }

    private void check() throws CancelledException {
        if (cancel.get() || (parentForCancel != null && parentForCancel.cancel.get())) throw new CancelledException();
    }

    private void report(String name) {
        if (progress != null) progress.update(name, bytesDone, bytesTotal, filesDone, filesTotal);
    }

    private void count(List<File> sources) {
        for (File s : sources) countRec(s);
    }

    private void countRec(File f) {
        if (f.isDirectory() && !isLink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) countRec(k);
        } else {
            filesTotal++;
            bytesTotal += f.length();
        }
    }

    private void copyRec(File src, File dst) throws IOException {
        check();
        if (src.isDirectory() && !isLink(src)) {
            if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException("Can't create folder " + dst.getName());
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyRec(k, new File(dst, k.getName()));
            dst.setLastModified(src.lastModified());
            return;
        }
        report(src.getName());
        boolean ok = false;
        try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                check();
                out.write(buf, 0, n);
                bytesDone += n;
                long now = System.nanoTime();
                if (now - lastReport > 150_000_000L) { lastReport = now; report(src.getName()); }
            }
            out.getFD().sync();
            ok = true;
        } finally {
            if (!ok) dst.delete();
        }
        dst.setLastModified(src.lastModified());
        filesDone++;
        report(src.getName());
    }

    private void deleteRec(File f) throws IOException {
        check();
        if (f.isDirectory() && !isLink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        if (!f.delete() && f.exists()) throw new IOException("Can't delete " + f.getName());
    }

    static boolean isLink(File f) {
        try { return Files.isSymbolicLink(f.toPath()); } catch (Exception e) { return false; }
    }

    static void checkNotInside(File src, File destDir) throws IOException {
        String s = src.getAbsolutePath(), d = destDir.getAbsolutePath();
        if (src.isDirectory() && (d.equals(s) || d.startsWith(s + "/")))
            throw new IOException("Can't put \"" + src.getName() + "\" inside itself");
    }

    /** {@code dir/name}, or {@code dir/name (2).ext} etc. if that exists. */
    static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    /** A name the filesystem (FAT/exFAT on USB too) will accept, or null if nothing is left. */
    static String cleanName(String name) {
        if (name == null) return null;
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || "\"*:<>?|".indexOf(c) >= 0) b.append('_'); else b.append(c);
        }
        String out = b.toString().trim();
        while (out.startsWith(".")) out = out.substring(1);   // no hidden files or "..": uploads stay visible
        if (out.length() > 200) {
            String ext = Kinds.ext(out);
            out = out.substring(0, 190) + (ext.isEmpty() ? "" : "." + ext);
        }
        return out.isEmpty() ? null : out;
    }

    static void copyStream(InputStream in, OutputStream out, byte[] buf) throws IOException {
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
