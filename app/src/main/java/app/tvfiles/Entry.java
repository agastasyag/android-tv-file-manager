package app.tvfiles;

import java.io.File;

/** One row in the browser: a file or folder, or a trash item / search hit. Fields are read once from disk. */
final class Entry {
    final File file;
    final String name;
    final boolean dir;
    final long size;
    final long modified;
    final int kind;
    /** Trash only: where the item came from (restore target). */
    String origin;
    /** Search only: the folder it was found in, shown as detail. */
    String where;

    Entry(File f) {
        this.file = f;
        this.name = f.getName();
        this.dir = f.isDirectory();
        this.size = dir ? 0 : f.length();
        this.modified = f.lastModified();
        this.kind = dir ? Kinds.FOLDER : Kinds.of(name);
    }

    String path() { return file.getAbsolutePath(); }
}
