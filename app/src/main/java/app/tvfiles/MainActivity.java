package app.tvfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements FileAdapter.Listener {
    static final String AUTHORITY = "app.tvfiles.files";
    static final String EXTRA_START = "start";
    static final String EXTRA_RESULT = "folder";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_FOCUS = "focus";

    private static final int SORT_NAME = 0, SORT_DATE = 1, SORT_SIZE = 2, SORT_TYPE = 3;
    private static final String ADB_GRANT = "adb shell appops set --uid app.tvfiles MANAGE_EXTERNAL_STORAGE allow";

    /** FolderPickerActivity overrides this: folders only, plus a "Use this folder" button. */
    protected boolean pickMode() { return false; }

    private SharedPreferences prefs;
    private List<Volumes.Vol> vols = new ArrayList<>();
    private File cwd;
    private int sort;
    private boolean sortDesc, grid, showHidden, accessSkipped;

    private TvRecyclerView list;
    private GridLayoutManager layout;
    private FileAdapter adapter;
    private TextView pathView, statusView, emptyView, selCount, btnPaste, btnClipCancel, btnView, btnHidden, btnSort;
    private View toolbar, toolbarRow, selbar, modebar, loadingView, accessView;
    private TextView btnModeMain, btnModeAlt, btnModeNewFolder, btnModeCancel;
    private LinearLayout places;
    private String placesSignature = "";

    private boolean selecting;
    private List<File> clip;
    private boolean clipMove;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int loadGen;
    private volatile boolean searchStop;
    private String searchQuery;
    private final Map<String, String> focusMemory = new HashMap<>();
    private String pendingFocusName;
    private boolean skipResumeReload;
    private View lastBarButton;
    private int lastListPos;
    private boolean loadFocusList;
    private String summary = "";
    private StorageManager.StorageVolumeCallback volumeCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        sort = prefs.getInt("sort", SORT_NAME);
        sortDesc = prefs.getBoolean("desc", false);
        grid = prefs.getBoolean("grid", false);
        showHidden = prefs.getBoolean("hidden", false);

        list = findViewById(R.id.list);
        pathView = findViewById(R.id.path);
        statusView = findViewById(R.id.status);
        emptyView = findViewById(R.id.empty);
        loadingView = findViewById(R.id.loading);
        toolbar = findViewById(R.id.toolbar);
        toolbarRow = findViewById(R.id.toolbarRow);
        selbar = findViewById(R.id.selbar);
        modebar = findViewById(R.id.modebar);
        selCount = findViewById(R.id.selCount);
        places = findViewById(R.id.places);
        btnPaste = findViewById(R.id.btnPaste);
        btnClipCancel = findViewById(R.id.btnClipCancel);
        btnView = findViewById(R.id.btnView);
        btnHidden = findViewById(R.id.btnHidden);
        btnSort = findViewById(R.id.btnSort);
        btnModeMain = findViewById(R.id.btnModeMain);
        btnModeAlt = findViewById(R.id.btnModeAlt);
        btnModeNewFolder = findViewById(R.id.btnModeNewFolder);
        btnModeCancel = findViewById(R.id.btnModeCancel);
        accessView = findViewById(R.id.access);

        adapter = new FileAdapter(this, this);
        adapter.grid = grid;
        layout = new GridLayoutManager(this, 1);
        list.setLayoutManager(layout);
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        list.setHasFixedSize(true);
        list.setItemViewCacheSize(4);
        list.upTarget = this::barTarget;
        list.getViewTreeObserver().addOnGlobalFocusChangeListener((o, n) -> {
            if (n != null && n.getParent() instanceof View && isBar((View) n.getParent())) lastBarButton = n;
        });
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol) applySpan(); });

        findViewById(R.id.btnNewFolder).setOnClickListener(v -> newFolder());
        findViewById(R.id.btnSelect).setOnClickListener(v -> enterSelect(null));
        findViewById(R.id.btnSearch).setOnClickListener(v -> askSearch());
        btnSort.setOnClickListener(v -> chooseSort());
        btnView.setOnClickListener(v -> toggleView());
        btnHidden.setOnClickListener(v -> {
            showHidden = !showHidden;
            prefs.edit().putBoolean("hidden", showHidden).apply();
            updateToolbar();
            reload();
        });
        btnPaste.setOnClickListener(v -> paste());
        btnClipCancel.setOnClickListener(v -> setClip(null, false));
        findViewById(R.id.btnCopy).setOnClickListener(v -> { setClip(selectedFiles(), false); exitSelect(); });
        findViewById(R.id.btnMove).setOnClickListener(v -> { setClip(selectedFiles(), true); exitSelect(); });
        findViewById(R.id.btnDelete).setOnClickListener(v -> confirmDelete(selectedFiles()));
        findViewById(R.id.btnAll).setOnClickListener(v -> {
            if (adapter.selected.size() == adapter.items.size()) adapter.selected.clear();
            else for (Entry e : adapter.items) adapter.selected.add(e.path());
            adapter.notifyDataSetChanged();
            updateSelCount();
        });
        findViewById(R.id.btnSelDone).setOnClickListener(v -> exitSelect());
        findViewById(R.id.btnAccessSettings).setOnClickListener(v -> openAccessSettings());
        findViewById(R.id.btnAccessRetry).setOnClickListener(v -> checkAccess());
        findViewById(R.id.btnAccessSkip).setOnClickListener(v -> { accessSkipped = true; accessView.setVisibility(View.GONE); reload(); list.focusPosition(0); });
        ((TextView) findViewById(R.id.accessText)).setText(
                "Without all-files access File Manager can only see a few folders.\n\n"
                + "Google TV has no switch for this, so grant it once from a computer on the same network:\n\n    "
                + ADB_GRANT + "\n\n"
                + "Then press \u201cCheck again\u201d. The access is removed when you uninstall the app.");

        vols = Volumes.list(this);
        String start = getIntent().getStringExtra(EXTRA_START);
        if (start == null && !pickMode()) start = prefs.getString("last", null);
        File s = start == null ? null : new File(start);
        cwd = s != null && s.isDirectory() && Volumes.of(vols, s) != null ? s : vols.get(0).root;

        if (pickMode()) {
            toolbar.setVisibility(View.GONE);
            String title = getIntent().getStringExtra(EXTRA_TITLE);
            showModebar(title == null ? "Use this folder" : title, null, true, "Cancel");
            btnModeMain.setOnClickListener(v -> {
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, cwd.getAbsolutePath()));
                finish();
            });
            btnModeNewFolder.setOnClickListener(v -> newFolder());
            btnModeCancel.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        }

        pendingFocusName = getIntent().getStringExtra(EXTRA_FOCUS);
        buildPlaces();
        updateToolbar();
        applySpan();
        load(true);

        volumeCallback = new StorageManager.StorageVolumeCallback() {
            @Override public void onStateChanged(StorageVolume volume) { main.post(MainActivity.this::onVolumesChanged); }
        };
        getSystemService(StorageManager.class).registerStorageVolumeCallback(getMainExecutor(), volumeCallback);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String start = intent.getStringExtra(EXTRA_START);
        if (start != null && new File(start).isDirectory()) {
            openDir(new File(start), intent.getStringExtra(EXTRA_FOCUS), true);
            skipResumeReload = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkAccess();
        refreshVolumes();
        if (skipResumeReload) skipResumeReload = false;
        else if (adapter.mode == FileAdapter.MODE_FILES && !adapter.items.isEmpty()) reload();   // pick up files that arrived meanwhile
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!pickMode() && cwd != null) prefs.edit().putString("last", cwd.getAbsolutePath()).apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        searchStop = true;
        if (volumeCallback != null) getSystemService(StorageManager.class).unregisterStorageVolumeCallback(volumeCallback);
        io.shutdownNow();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) FileAdapter.clearThumbs();
    }

    // ---------------------------------------------------------------- access

    private void checkAccess() {
        boolean ok = Environment.isExternalStorageManager();
        boolean show = !ok && !accessSkipped;
        boolean wasShown = accessView.getVisibility() == View.VISIBLE;
        accessView.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) findViewById(R.id.btnAccessSettings).requestFocus();
        else if (wasShown) { reload(); list.focusPosition(0); }
    }

    private void openAccessSettings() {
        Intent[] tries = {
                new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        };
        for (Intent i : tries) {
            try { startActivity(i); return; } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
        Ui.message(this, "No settings screen on this TV", "Grant it over ADB instead:\n\n" + ADB_GRANT);
    }

    // ---------------------------------------------------------------- sidebar

    private void onVolumesChanged() {
        refreshVolumes();
        if (adapter.mode == FileAdapter.MODE_FILES && (cwd == null || !cwd.isDirectory() || Volumes.of(vols, cwd) == null)) {
            Ui.toast(this, "That drive was removed");
            openDir(vols.get(0).root, null, false);
        }
    }

    private void refreshVolumes() {
        vols = Volumes.list(this);
        StringBuilder sig = new StringBuilder();
        for (Volumes.Vol v : vols) sig.append(v.root).append('|').append(v.label).append(';');
        if (!sig.toString().equals(placesSignature)) buildPlaces();
        else updatePlaceBars();
    }

    private void buildPlaces() {
        boolean hadFocus = places.hasFocus();
        places.removeAllViews();
        StringBuilder sig = new StringBuilder();
        for (Volumes.Vol v : vols) {
            sig.append(v.root).append('|').append(v.label).append(';');
            View item = addPlace(v.removable ? R.drawable.ic_usb : R.drawable.ic_storage, v.label, () -> openDir(v.root, null, true));
            item.setTag(v.root.getAbsolutePath());
        }
        placesSignature = sig.toString();
        updatePlaceBars();
        if (!pickMode()) {
            View gap = new View(this);
            gap.setLayoutParams(new LinearLayout.LayoutParams(1, dp(14)));
            places.addView(gap);
            addPlace(R.drawable.ic_phone, "Receive from phone", () ->
                    startActivity(new Intent(this, ReceiveActivity.class)));
            addPlace(R.drawable.ic_apps, "Installed from here", () ->
                    startActivity(new Intent(this, InstalledActivity.class)));
            addPlace(R.drawable.ic_trash, "Trash", this::showTrash);
        }
        markCurrentPlace();
        if (hadFocus && places.getChildCount() > 0) places.getChildAt(0).requestFocus();
    }

    private View addPlace(int icon, String label, Runnable onClick) {
        View item = LayoutInflater.from(this).inflate(R.layout.place_item, places, false);
        ((ImageView) item.findViewById(R.id.icon)).setImageResource(icon);
        ((ImageView) item.findViewById(R.id.icon)).setColorFilter(getColor(R.color.text_dim));
        ((TextView) item.findViewById(R.id.label)).setText(label);
        item.setOnClickListener(v -> onClick.run());
        places.addView(item);
        return item;
    }

    private void updatePlaceBars() {
        for (int i = 0; i < places.getChildCount(); i++) {
            View item = places.getChildAt(i);
            if (!(item.getTag() instanceof String)) continue;
            for (Volumes.Vol v : vols) {
                if (!v.root.getAbsolutePath().equals(item.getTag())) continue;
                ProgressBar bar = item.findViewById(R.id.bar);
                TextView sub = item.findViewById(R.id.sub);
                if (v.total > 0) {
                    long used = v.total - v.free;
                    int permille = (int) (used * 1000 / v.total);
                    bar.setVisibility(View.VISIBLE);
                    bar.setProgressDrawable(getDrawable(permille > 900 ? R.drawable.usage_bar_warn : R.drawable.usage_bar));
                    bar.setProgress(permille);
                    sub.setVisibility(View.VISIBLE);
                    sub.setText(Formatter.formatShortFileSize(this, v.free) + " free of " + Formatter.formatShortFileSize(this, v.total)
                            + (v.readOnly ? " · read-only" : ""));
                }
            }
        }
    }

    private void markCurrentPlace() {
        Volumes.Vol cur = adapter.mode == FileAdapter.MODE_FILES && cwd != null ? Volumes.of(vols, cwd) : null;
        for (int i = 0; i < places.getChildCount(); i++) {
            View item = places.getChildAt(i);
            Object tag = item.getTag();
            item.setActivated(cur != null && tag instanceof String && tag.equals(cur.root.getAbsolutePath()));
        }
    }

    // ---------------------------------------------------------------- loading

    private void openDir(File dir, String focusName, boolean focusList) {
        if (selecting) exitSelect();
        if (adapter.mode != FileAdapter.MODE_FILES) leaveMode();
        if (cwd != null) {
            View f = getCurrentFocus();
            RecyclerView.ViewHolder vh = f == null ? null : list.findContainingViewHolder(f);
            if (vh instanceof FileAdapter.Holder && ((FileAdapter.Holder) vh).entry != null)
                focusMemory.put(cwd.getAbsolutePath(), ((FileAdapter.Holder) vh).entry.name);
        }
        cwd = dir;
        pendingFocusName = focusName != null ? focusName : focusMemory.get(dir.getAbsolutePath());
        load(focusList);
    }

    /** Re-reads the folder, keeping focus on the same item. */
    private void reload() {
        if (adapter.mode == FileAdapter.MODE_TRASH) { showTrash(); return; }
        if (adapter.mode != FileAdapter.MODE_FILES) return;
        View f = getCurrentFocus();
        RecyclerView.ViewHolder vh = f == null ? null : list.findContainingViewHolder(f);
        boolean inList = vh instanceof FileAdapter.Holder;
        if (inList && ((FileAdapter.Holder) vh).entry != null) pendingFocusName = ((FileAdapter.Holder) vh).entry.name;
        load(inList);
    }

    private void load(boolean focusList) {
        if (loadFocusList) { focusList = true; loadFocusList = false; }
        final boolean wantListFocus = focusList;
        final int gen = ++loadGen;
        final File dir = cwd;
        final boolean hidden = showHidden, foldersOnly = pickMode();
        final Comparator<Entry> cmp = comparator();
        main.postDelayed(() -> { if (gen == loadGen && loadingView.getTag() == null) loadingView.setVisibility(View.VISIBLE); }, 200);
        loadingView.setTag(null);
        io.execute(() -> {
            File[] files = dir.listFiles();
            List<Entry> out = new ArrayList<>(files == null ? 0 : files.length);
            if (files != null) {
                for (File f : files) {
                    String n = f.getName();
                    if (!hidden && n.startsWith(".")) continue;
                    Entry e = new Entry(f);
                    if (foldersOnly && !e.dir) continue;
                    out.add(e);
                }
                Collections.sort(out, cmp);
            }
            main.post(() -> {
                if (gen != loadGen) return;
                loadingView.setTag(Boolean.TRUE);
                loadingView.setVisibility(View.GONE);
                show(out, files == null ? (dir.exists() ? "Can't read this folder" + (Environment.isExternalStorageManager() ? "" : "\n(all-files access not granted)") : "Folder not found") : (foldersOnly ? "No folders here" : "This folder is empty"), wantListFocus);
            });
        });
    }

    private void show(List<Entry> entries, String emptyText, boolean focusList) {
        adapter.items.clear();
        adapter.items.addAll(entries);
        adapter.notifyDataSetChanged();
        emptyView.setText(emptyText);
        emptyView.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        pathView.setText(prettyPath(cwd));
        markCurrentPlace();

        int folders = 0;
        for (Entry e : entries) if (e.dir) folders++;
        Volumes.Vol v = Volumes.of(vols, cwd);
        summary = count(folders, "folder") + " · " + count(entries.size() - folders, "file")
                + (v != null && v.total > 0 ? " · " + Formatter.formatShortFileSize(this, v.free) + " free" : "")
                + (pickMode() ? "" : " · Hold OK for options");
        updateStatus();

        int idx = 0;
        if (pendingFocusName != null) {
            for (int i = 0; i < entries.size(); i++) if (entries.get(i).name.equals(pendingFocusName)) { idx = i; break; }
            pendingFocusName = null;
        }
        if (focusList || getCurrentFocus() == null) {
            if (!entries.isEmpty()) list.focusPosition(idx);
            else if (pickMode()) btnModeMain.requestFocus();
            else findViewById(R.id.btnNewFolder).requestFocus();
        } else {
            layout.scrollToPosition(idx);
        }
    }

    private String prettyPath(File dir) {
        if (dir == null) return "";
        Volumes.Vol v = Volumes.of(vols, dir);
        if (v == null) return dir.getAbsolutePath();
        String rel = dir.getAbsolutePath().substring(v.root.getAbsolutePath().length());
        return v.label + rel.replace("/", "  \u203A  ");
    }

    private static String count(int n, String what) { return n + " " + what + (n == 1 ? "" : "s"); }

    private void updateStatus() {
        if (selecting) statusView.setText(adapter.selected.size() + " selected · OK selects/unselects · Back to finish");
        else if (clip != null) statusView.setText(clip.size() + (clip.size() == 1 ? " item" : " items") + " ready to " + (clipMove ? "move" : "copy")
                + ": open the destination folder and press " + (clipMove ? "Move" : "Paste") + " here");
        else statusView.setText(summary);
    }

    // ---------------------------------------------------------------- sorting & view

    private Comparator<Entry> comparator() {
        final int s = sort;
        final boolean desc = sortDesc;
        return (a, b) -> {
            if (a.dir != b.dir) return a.dir ? -1 : 1;
            int c;
            switch (s) {
                case SORT_DATE: c = Long.compare(a.modified, b.modified); break;
                case SORT_SIZE: c = Long.compare(a.size, b.size); break;
                case SORT_TYPE: c = Kinds.ext(a.name).compareTo(Kinds.ext(b.name)); break;
                default: c = 0;
            }
            if (c == 0) c = Kinds.natural(a.name, b.name);
            return desc ? -c : c;
        };
    }

    private void chooseSort() {
        String[] names = {"Name", "Date modified", "Size", "Type"};
        String[] items = new String[names.length + 1];
        for (int i = 0; i < names.length; i++) items[i] = (i == sort ? "\u2713  " : "     ") + names[i];
        items[names.length] = sortDesc ? "Order: descending (Z\u2192A, newest, largest first)" : "Order: ascending (A\u2192Z, oldest, smallest first)";
        Ui.builder(this).setTitle("Sort by").setItems(items, (d, w) -> {
            if (w == names.length) sortDesc = !sortDesc;
            else {
                if (w != sort) sortDesc = (w == SORT_DATE || w == SORT_SIZE);    // newest/largest first is what you usually want
                sort = w;
            }
            prefs.edit().putInt("sort", sort).putBoolean("desc", sortDesc).apply();
            updateToolbar();
            reload();
        }).show();
    }

    private void toggleView() {
        grid = !grid;
        prefs.edit().putBoolean("grid", grid).apply();
        adapter.grid = grid;
        applySpan();
        adapter.notifyDataSetChanged();
        updateToolbar();
    }

    private void applySpan() {
        int span = 1;
        if (grid) {
            int w = list.getWidth() - list.getPaddingLeft() - list.getPaddingRight();
            span = w <= 0 ? 5 : Math.max(2, w / dp(128));
        }
        if (layout.getSpanCount() != span) layout.setSpanCount(span);
    }

    private void updateToolbar() {
        btnView.setText(grid ? "List" : "Grid");
        btnHidden.setText(showHidden ? "Hide hidden" : "Show hidden");
        String[] s = {"Name", "Date", "Size", "Type"};
        btnSort.setText("Sort: " + s[sort] + (sortDesc ? " \u2193" : " \u2191"));
        boolean hasClip = clip != null && !clip.isEmpty();
        btnPaste.setVisibility(hasClip ? View.VISIBLE : View.GONE);
        btnClipCancel.setVisibility(hasClip ? View.VISIBLE : View.GONE);
        if (hasClip) btnPaste.setText((clipMove ? "Move " : "Paste ") + clip.size() + " here");
        updateStatus();
    }

    // ---------------------------------------------------------------- item actions

    @Override
    public void onOpen(int position, Entry e) {
        if (adapter.mode == FileAdapter.MODE_TRASH) { trashItemMenu(e); return; }
        if (selecting) { toggleSelected(position, e); return; }
        if (e.dir) { openDir(e.file, null, true); return; }
        if (pickMode()) return;
        openFile(e);
    }

    @Override
    public void onOptions(int position, Entry e) {
        if (adapter.mode == FileAdapter.MODE_TRASH) { trashItemMenu(e); return; }
        if (pickMode()) return;
        if (selecting) { toggleSelected(position, e); return; }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (adapter.mode == FileAdapter.MODE_SEARCH) {
            labels.add("Show in folder");
            actions.add(() -> openDir(e.file.getParentFile(), e.name, true));
        }
        labels.add("Open");
        actions.add(() -> onOpen(position, e));
        if (!e.dir) {
            labels.add("Open with\u2026");
            actions.add(() -> view(e.file, Kinds.mime(e.name), true));
        }
        if (e.kind == Kinds.APK) {
            labels.add("Install");
            actions.add(() -> openApk(e.file));
        }
        labels.add("Copy");
        actions.add(() -> setClip(Collections.singletonList(e.file), false));
        labels.add("Move");
        actions.add(() -> setClip(Collections.singletonList(e.file), true));
        labels.add("Rename");
        actions.add(() -> rename(e));
        labels.add("Delete");
        actions.add(() -> confirmDelete(Collections.singletonList(e.file)));
        if (adapter.mode == FileAdapter.MODE_FILES) {
            labels.add("Select (multi-select)");
            actions.add(() -> enterSelect(e));
        }
        if (e.dir) {
            labels.add("Receive files from phone here");
            actions.add(() -> startActivity(new Intent(this, ReceiveActivity.class).putExtra(ReceiveActivity.EXTRA_DEST, e.path())));
        }
        labels.add("Details");
        actions.add(() -> details(e));
        Ui.builder(this).setTitle(e.name).setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run()).show();
    }

    @Override
    public void onFocus(int position, Entry e) {
        lastListPos = position;
        if (grid && !selecting && clip == null) {
            String d = e.dir ? "Folder" : Formatter.formatShortFileSize(this, e.size);
            statusView.setText(e.name + "  ·  " + d + "  ·  " + DateUtils.formatDateTime(this, e.modified,
                    DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH));
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        // Menu / Info key = options for the focused item (same as holding OK).
        int k = ev.getKeyCode();
        if ((k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) && ev.getAction() == KeyEvent.ACTION_UP) {
            View f = getCurrentFocus();
            RecyclerView.ViewHolder vh = f == null ? null : list.findContainingViewHolder(f);
            if (vh instanceof FileAdapter.Holder && ((FileAdapter.Holder) vh).entry != null) {
                int p = vh.getBindingAdapterPosition();
                if (p >= 0) onOptions(p, ((FileAdapter.Holder) vh).entry);
                return true;
            }
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override
    public void onBackPressed() {
        if (accessView.getVisibility() == View.VISIBLE) { super.onBackPressed(); return; }
        if (selecting) { exitSelect(); return; }
        if (adapter.mode != FileAdapter.MODE_FILES) { searchStop = true; openDir(cwd, null, true); return; }
        File parent = cwd.getParentFile();
        Volumes.Vol v = Volumes.of(vols, cwd);
        boolean atRoot = v == null || cwd.getAbsolutePath().equals(v.root.getAbsolutePath()) || parent == null;
        if (atRoot) {
            if (pickMode()) setResult(RESULT_CANCELED);
            super.onBackPressed();
            return;
        }
        openDir(parent, cwd.getName(), true);
    }

    void openFile(Entry e) {
        switch (e.kind) {
            case Kinds.IMAGE:
                startActivity(new Intent(this, ImageViewerActivity.class).putExtra(ImageViewerActivity.EXTRA_PATH, e.path()));
                return;
            case Kinds.APK:
                openApk(e.file);
                return;
            default:
                view(e.file, Kinds.mime(e.name), false);
        }
    }

    private void openApk(File f) {
        startActivity(new Intent(this, ApkActivity.class).putExtra(ApkActivity.EXTRA_PATH, f.getAbsolutePath()));
    }

    /** Hands the file to another app (VLC, Jellyfin, ...) through FileProvider: a read grant for this one file. */
    private static final String STUBS = "com.android.tv.frameworkpackagestubs";

    private void view(File f, String mime, boolean chooser) {
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(this, AUTHORITY, f);
        } catch (IllegalArgumentException ex) {
            Ui.message(this, "Can't share this file", String.valueOf(ex.getMessage()));
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("title", f.getName())                // VLC and MX Player show this instead of the content:// id
                .putExtra(Intent.EXTRA_TITLE, f.getName());
        // Google TV answers many types with com.android.tv.frameworkpackagestubs, which only shows
        // "not supported". Treat that as no app, and keep it out of the chooser.
        List<ComponentName> stubs = new ArrayList<>();
        int real = 0;
        for (android.content.pm.ResolveInfo ri : getPackageManager().queryIntentActivities(i, 0)) {
            if (ri.activityInfo == null) continue;
            if (ri.activityInfo.packageName.equals(STUBS)) stubs.add(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
            else real++;
        }
        try {
            if (real == 0) throw new ActivityNotFoundException();
            if (chooser) {
                Intent c = Intent.createChooser(i, "Open " + f.getName() + " with");
                if (!stubs.isEmpty()) c.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, stubs.toArray(new ComponentName[0]));
                startActivity(c);
            } else {
                startActivity(i);
            }
        } catch (ActivityNotFoundException ex) {
            if (Kinds.of(f.getName()) == Kinds.IMAGE) {
                Ui.message(this, "No other app opens images", "This TV has no image app installed. Use OK on the file to view it in File Manager.");
                return;
            }
            String[] as = {"Video", "Audio", "Image", "Text", "Any app"};
            String[] mimes = {"video/*", "audio/*", "image/*", "text/plain", "*/*"};
            Ui.builder(this).setTitle("No app opens ." + Kinds.ext(f.getName()) + " files. Open as\u2026")
                    .setItems(as, (d, w) -> view(f, mimes[w], true)).show();
        }
    }

    // ---------------------------------------------------------------- selection & clipboard

    private void enterSelect(Entry first) {
        if (adapter.mode != FileAdapter.MODE_FILES || adapter.items.isEmpty()) return;
        selecting = true;
        adapter.selected.clear();
        if (first != null) adapter.selected.add(first.path());
        adapter.notifyDataSetChanged();
        toolbar.setVisibility(View.GONE);
        selbar.setVisibility(View.VISIBLE);
        updateSelCount();
        if (first == null) list.focusPosition(0);
    }

    private void exitSelect() {
        boolean barHadFocus = selbar.hasFocus();
        selecting = false;
        adapter.selected.clear();
        adapter.notifyDataSetChanged();
        selbar.setVisibility(View.GONE);
        if (!pickMode()) toolbar.setVisibility(View.VISIBLE);
        updateStatus();
        if (barHadFocus) list.focusPosition(lastListPos);
    }

    private void toggleSelected(int pos, Entry e) {
        if (!adapter.selected.remove(e.path())) adapter.selected.add(e.path());
        adapter.notifyItemChanged(pos);
        updateSelCount();
    }

    private void updateSelCount() {
        int n = adapter.selected.size();
        selCount.setText(n + " selected");
        for (int id : new int[]{R.id.btnCopy, R.id.btnMove, R.id.btnDelete}) findViewById(id).setEnabled(n > 0);
        updateStatus();
    }

    private List<File> selectedFiles() {
        List<File> out = new ArrayList<>();
        for (Entry e : adapter.items) if (adapter.selected.contains(e.path())) out.add(e.file);
        return out;
    }

    private void setClip(List<File> files, boolean move) {
        boolean clipButtonFocused = btnPaste.isFocused() || btnClipCancel.isFocused();
        clip = files == null || files.isEmpty() ? null : new ArrayList<>(files);
        clipMove = move;
        updateToolbar();
        if (clipButtonFocused && clip == null) {
            if (adapter.items.isEmpty()) findViewById(R.id.btnNewFolder).requestFocus(); else list.focusPosition(lastListPos);
        }
        if (clip != null) Ui.toast(this, (move ? "Move: " : "Copy: ") + "open the destination folder, then press " + (move ? "Move" : "Paste") + " here");
    }

    private void paste() {
        if (clip == null || adapter.mode != FileAdapter.MODE_FILES) return;
        final List<File> src = clip;
        final boolean move = clipMove;
        final File dest = cwd;
        runJob(move ? "Moving" : "Copying", ops -> { if (move) ops.move(src, dest); else ops.copy(src, dest); },
                () -> { setClip(null, false); pendingFocusName = src.get(0).getName(); });
    }

    // ---------------------------------------------------------------- operations

    private void newFolder() {
        Ui.input(this, "New folder in " + cwd.getName(), "New folder", 10, "Create", name -> {
            String n = FileOps.cleanName(name);
            if (n == null) return;
            File f = new File(cwd, n);
            if (f.exists()) { Ui.toast(this, "\u201c" + n + "\u201d already exists"); return; }
            if (!f.mkdirs()) { Ui.message(this, "Couldn't create folder", "This location may be read-only."); return; }
            pendingFocusName = n;
            load(true);
        });
    }

    private void rename(Entry e) {
        int dot = e.dir ? -1 : e.name.lastIndexOf('.');
        Ui.input(this, "Rename", e.name, dot > 0 ? dot : e.name.length(), "Rename", name -> {
            String n = FileOps.cleanName(name);
            if (n == null || n.equals(e.name)) return;
            File target = new File(e.file.getParentFile(), n);
            if (target.exists() && !n.equalsIgnoreCase(e.name)) { Ui.toast(this, "\u201c" + n + "\u201d already exists"); return; }
            if (!e.file.renameTo(target)) { Ui.message(this, "Couldn't rename", "This location may be read-only."); return; }
            if (adapter.mode == FileAdapter.MODE_FILES) { pendingFocusName = n; load(true); }
            else { adapter.items.remove(e); adapter.notifyDataSetChanged(); }
        });
    }

    private void confirmDelete(List<File> files) {
        if (files.isEmpty()) return;
        String what = files.size() == 1 ? "\u201c" + files.get(0).getName() + "\u201d" : files.size() + " items";
        boolean inTrash = files.get(0).getAbsolutePath().contains("/" + Trash.DIR + "/");
        AlertDialog.Builder b = Ui.builder(this).setTitle("Delete " + what + "?").setNegativeButton("Cancel", null);
        Runnable permanent = () -> runJob("Deleting", ops -> ops.delete(files), this::afterDelete);
        if (inTrash) {
            b.setMessage("This can't be undone.").setPositiveButton("Delete permanently", (d, w) -> permanent.run());
        } else {
            b.setMessage("Move to Trash keeps " + (files.size() == 1 ? "it" : "them") + " on the same drive so you can restore " + (files.size() == 1 ? "it" : "them") + " later (sidebar \u203A Trash). "
                    + "Delete permanently frees the space now and can't be undone.")
                    .setPositiveButton("Move to Trash", (d, w) -> runJob("Moving to Trash", ops -> Trash.moveToTrash(vols, files), this::afterDelete))
                    .setNeutralButton("Delete permanently", (d, w) ->
                            Ui.builder(this).setTitle("Permanently delete " + what + "?").setMessage("This can't be undone.")
                                    .setPositiveButton("Delete", (d2, w2) -> permanent.run()).setNegativeButton("Cancel", null).show());
        }
        AlertDialog d = b.show();
        d.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();
    }

    private void afterDelete() {
        if (selecting) exitSelect();
        if (adapter.mode == FileAdapter.MODE_SEARCH) {
            List<Entry> keep = new ArrayList<>();
            for (Entry e : adapter.items) if (e.file.exists()) keep.add(e);
            adapter.items.clear();
            adapter.items.addAll(keep);
            adapter.notifyDataSetChanged();
        }
    }

    private void details(Entry e) {
        String type = e.dir ? "Folder" : Kinds.mime(e.name);
        String base = "Location: " + e.file.getParent() + "\n"
                + "Type: " + type + "\n"
                + "Modified: " + DateUtils.formatDateTime(this, e.modified, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_SHOW_TIME) + "\n"
                + "Size: ";
        AlertDialog d = Ui.builder(this).setTitle(e.name)
                .setMessage(base + (e.dir ? "calculating\u2026" : Formatter.formatFileSize(this, e.size) + " (" + e.size + " bytes)"))
                .setPositiveButton("OK", null).show();
        if (e.dir) {
            new Thread(() -> {
                long[] acc = new long[2];
                ArrayDeque<File> stack = new ArrayDeque<>();
                stack.push(e.file);
                while (!stack.isEmpty() && d.isShowing()) {
                    File[] kids = stack.pop().listFiles();
                    if (kids == null) continue;
                    for (File k : kids) {
                        if (k.isDirectory() && !FileOps.isLink(k)) stack.push(k); else { acc[0] += k.length(); acc[1]++; }
                    }
                }
                main.post(() -> { if (d.isShowing()) d.setMessage(base + Formatter.formatFileSize(this, acc[0]) + " in " + count((int) acc[1], "file")); });
            }, "du").start();
        }
    }

    interface Job { void run(FileOps ops) throws IOException; }

    /** Runs a file operation on a worker thread with a progress dialog (shown only if it takes over 250 ms). */
    private void runJob(String title, Job job, Runnable after) {
        View v = getLayoutInflater().inflate(R.layout.dialog_progress, null);
        TextView name = v.findViewById(R.id.pName), detail = v.findViewById(R.id.pDetail);
        ProgressBar bar = v.findViewById(R.id.pBar);
        AlertDialog d = Ui.builder(this).setTitle(title).setView(v).setCancelable(false).setNegativeButton("Cancel", null).create();
        final long[] last = {0};
        FileOps ops = new FileOps((cur, done, total, fd, ft) -> {
            long now = System.nanoTime();
            if (now - last[0] < 100_000_000L) return;
            last[0] = now;
            main.post(() -> {
                name.setText(cur);
                if (total > 0) {
                    bar.setProgress((int) (done * 1000 / total));
                    detail.setText(Formatter.formatShortFileSize(this, done) + " of " + Formatter.formatShortFileSize(this, total)
                            + "  ·  " + fd + " of " + count(ft, "file"));
                } else if (ft > 0) {
                    bar.setProgress(fd * 1000 / ft);
                    detail.setText(fd + " of " + ft);
                }
            });
        });
        Runnable showIt = () -> {
            d.show();
            d.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener(x -> {
                ops.cancel.set(true);
                ((TextView) x).setText("Stopping\u2026");
            });
        };
        main.postDelayed(showIt, 250);
        new Thread(() -> {
            IOException err = null;
            try { job.run(ops); } catch (IOException ex) { err = ex; }
            catch (RuntimeException ex) { err = new IOException(ex.toString()); }
            final IOException fe = err;
            main.post(() -> {
                main.removeCallbacks(showIt);
                if (d.isShowing()) d.dismiss();
                if (isDestroyed()) return;
                if (after != null) after.run();
                refreshVolumes();
                if (adapter.mode == FileAdapter.MODE_TRASH) showTrash();
                else if (adapter.mode == FileAdapter.MODE_FILES) {
                    String keep = pendingFocusName;
                    loadFocusList = true;
                    reload();
                    if (keep != null) pendingFocusName = keep;
                }
                if (fe instanceof FileOps.CancelledException) Ui.toast(this, "Stopped");
                else if (fe != null) Ui.message(this, title + " failed", String.valueOf(fe.getMessage()));
            });
        }, "fileop").start();
    }

    // ---------------------------------------------------------------- search

    private void askSearch() {
        Ui.input(this, "Search in " + (cwd.getName().isEmpty() ? prettyPath(cwd) : cwd.getName()) + " and its subfolders",
                searchQuery == null ? "" : searchQuery, searchQuery == null ? 0 : searchQuery.length(), "Search", q -> {
                    if (!q.isEmpty()) search(q);
                });
    }

    private void search(String query) {
        searchQuery = query;
        searchStop = false;
        if (selecting) exitSelect();
        adapter.mode = FileAdapter.MODE_SEARCH;
        adapter.items.clear();
        adapter.notifyDataSetChanged();
        final File root = cwd;
        final String q = query.toLowerCase(Locale.ROOT);
        final boolean hidden = showHidden;
        final int gen = ++loadGen;
        pathView.setText("Search: \u201c" + query + "\u201d in " + prettyPath(root));
        toolbar.setVisibility(View.GONE);
        showModebar("New search", "Stop", false, "Close search");
        btnModeMain.setOnClickListener(v -> askSearch());
        btnModeAlt.setOnClickListener(v -> searchStop = true);
        btnModeCancel.setOnClickListener(v -> { searchStop = true; openDir(cwd, null, true); });
        btnModeMain.requestFocus();
        emptyView.setVisibility(View.GONE);
        statusView.setText("Searching\u2026");
        new Thread(() -> {
            List<Entry> batch = new ArrayList<>();
            int found = 0;
            long lastPost = System.nanoTime();
            ArrayDeque<File> queue = new ArrayDeque<>();
            queue.add(root);
            while (!queue.isEmpty() && !searchStop && found < 2000) {
                File dir = queue.poll();
                File[] kids = dir.listFiles();
                if (kids == null) continue;
                for (File k : kids) {
                    String n = k.getName();
                    if (!hidden && n.startsWith(".")) continue;
                    if (n.equals(Trash.DIR)) continue;
                    boolean isDir = k.isDirectory();
                    if (isDir && !FileOps.isLink(k)) queue.add(k);
                    if (n.toLowerCase(Locale.ROOT).contains(q)) {
                        Entry e = new Entry(k);
                        e.where = prettyPath(dir);
                        batch.add(e);
                        found++;
                    }
                }
                long now = System.nanoTime();
                if (!batch.isEmpty() && now - lastPost > 300_000_000L) {
                    lastPost = now;
                    final List<Entry> b = new ArrayList<>(batch);
                    batch.clear();
                    final int f = found;
                    main.post(() -> addResults(gen, b, "Searching\u2026 " + f + " found"));
                }
            }
            final int total = found;
            final boolean stopped = searchStop;
            main.post(() -> {
                addResults(gen, batch, total + (total == 1 ? " match" : " matches") + (stopped ? " (stopped)" : total >= 2000 ? " (first 2000)" : "")
                        + " · Hold OK for options");
                if (gen != loadGen) return;
                btnModeAlt.setVisibility(View.GONE);
                if (adapter.items.isEmpty()) { emptyView.setText("Nothing matches \u201c" + query + "\u201d"); emptyView.setVisibility(View.VISIBLE); }
            });
        }, "search").start();
    }

    private void addResults(int gen, List<Entry> b, String status) {
        if (gen != loadGen || adapter.mode != FileAdapter.MODE_SEARCH) return;
        boolean first = adapter.items.isEmpty();
        int start = adapter.items.size();
        adapter.items.addAll(b);
        adapter.notifyItemRangeInserted(start, b.size());
        statusView.setText(status);
        if (first && !b.isEmpty() && modebar.hasFocus()) list.focusPosition(0);
    }

    // ---------------------------------------------------------------- trash

    private void showTrash() {
        if (selecting) exitSelect();
        adapter.mode = FileAdapter.MODE_TRASH;
        ++loadGen;
        List<Entry> items = Trash.list(vols);
        adapter.items.clear();
        adapter.items.addAll(items);
        adapter.notifyDataSetChanged();
        pathView.setText("Trash");
        markCurrentPlace();
        toolbar.setVisibility(View.GONE);
        showModebar("Empty trash", null, false, "Close");
        btnModeMain.setEnabled(!items.isEmpty());
        btnModeMain.setOnClickListener(v -> Ui.builder(this).setTitle("Empty trash?")
                .setMessage("Permanently deletes " + count(adapter.items.size(), "item") + ". This can't be undone.")
                .setPositiveButton("Empty trash", (d, w) -> runJob("Emptying trash", ops -> Trash.purge(ops, new ArrayList<>(adapter.items)), null))
                .setNegativeButton("Cancel", null).show().getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus());
        btnModeCancel.setOnClickListener(v -> openDir(cwd, null, true));
        long bytes = 0;
        for (Entry e : items) bytes += e.size;
        emptyView.setText("Trash is empty");
        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        statusView.setText(count(items.size(), "item") + (bytes > 0 ? " · files use " + Formatter.formatShortFileSize(this, bytes) : "")
                + " · OK to restore or delete");
        if (!items.isEmpty()) list.focusPosition(0); else btnModeCancel.requestFocus();
    }

    private void trashItemMenu(Entry e) {
        String to = e.origin == null ? "?" : e.origin;
        Ui.builder(this).setTitle(Trash.displayName(e))
                .setMessage("Deleted from " + to)
                .setPositiveButton("Restore", (d, w) -> {
                    try {
                        File back = Trash.restore(e);
                        Ui.toast(this, "Restored to " + back.getParent());
                    } catch (IOException ex) {
                        Ui.message(this, "Restore failed", String.valueOf(ex.getMessage()));
                    }
                    showTrash();
                })
                .setNeutralButton("Delete permanently", (d, w) ->
                        runJob("Deleting", ops -> Trash.purge(ops, Collections.singletonList(e)), null))
                .setNegativeButton("Cancel", null).show();
    }

    // ---------------------------------------------------------------- mode bar

    private boolean isBar(View v) { return v == toolbar || v == toolbarRow || v == selbar || v == modebar; }

    /** Up from the list's top row: the bar button last used, else the bar's first visible button. */
    private View barTarget() {
        if (lastBarButton != null && lastBarButton.isShown() && lastBarButton.isEnabled()) return lastBarButton;
        for (View bar : new View[]{selbar, modebar, toolbarRow}) {
            if (!bar.isShown()) continue;
            ViewGroup g = (ViewGroup) bar;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c.getVisibility() == View.VISIBLE && c.isFocusable() && c.isEnabled()) return c;
            }
        }
        return null;
    }

    private void showModebar(String mainLabel, String altLabel, boolean newFolder, String cancelLabel) {
        modebar.setVisibility(View.VISIBLE);
        btnModeMain.setText(mainLabel);
        btnModeMain.setEnabled(true);
        btnModeAlt.setVisibility(altLabel == null ? View.GONE : View.VISIBLE);
        if (altLabel != null) btnModeAlt.setText(altLabel);
        btnModeNewFolder.setVisibility(newFolder ? View.VISIBLE : View.GONE);
        btnModeCancel.setText(cancelLabel);
    }

    private void leaveMode() {
        adapter.mode = FileAdapter.MODE_FILES;
        if (!pickMode()) {
            modebar.setVisibility(View.GONE);
            toolbar.setVisibility(View.VISIBLE);
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
