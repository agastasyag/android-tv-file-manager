package app.tvfiles;

/** The browser in folder-only mode with a "Use this folder" button; returns the folder in EXTRA_RESULT. */
public class FolderPickerActivity extends MainActivity {
    @Override protected boolean pickMode() { return true; }
}
