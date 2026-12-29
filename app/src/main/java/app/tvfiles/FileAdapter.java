package app.tvfiles;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class FileAdapter extends RecyclerView.Adapter<FileAdapter.Holder> {
    interface Listener {
        void onOpen(int position, Entry e);
        void onOptions(int position, Entry e);
        void onFocus(int position, Entry e);
    }

    static final int MODE_FILES = 0, MODE_TRASH = 1, MODE_SEARCH = 2;

    private final Context ctx;
    private final Listener listener;
    final List<Entry> items = new ArrayList<>();
    final Set<String> selected = new HashSet<>();
    boolean grid;
    int mode = MODE_FILES;

    // Thumbnails (grid view only): one background thread, ~6 MB cache, so a big photo folder can't eat the TV's RAM.
    private static final LruCache<String, Bitmap> THUMBS = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final Set<String> NO_THUMB = new HashSet<>();
    private static final ExecutorService THUMB_EXEC = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    FileAdapter(Context ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
        setHasStableIds(true);
    }

    @Override public long getItemId(int position) { return items.get(position).path().hashCode(); }

    @Override public int getItemViewType(int position) { return grid ? 1 : 0; }

    @Override public int getItemCount() { return items.size(); }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(ctx).inflate(viewType == 1 ? R.layout.item_grid : R.layout.item_list, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        Entry e = items.get(position);
        h.entry = e;
        h.name.setText(mode == MODE_TRASH ? Trash.displayName(e) : e.name);
        h.icon.setImageResource(Kinds.icon(e.kind));
        h.icon.setColorFilter(ctx.getColor(Kinds.tint(e.kind)));
        h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        h.itemView.setActivated(selected.contains(e.path()));
        if (h.check != null) h.check.setVisibility(selected.contains(e.path()) ? View.VISIBLE : View.GONE);
        if (h.detail != null) h.detail.setText(detail(e));
        if (grid && (e.kind == Kinds.IMAGE || e.kind == Kinds.VIDEO)) loadThumb(h, e);
    }

    private String detail(Entry e) {
        String when = DateUtils.formatDateTime(ctx, e.modified,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH);
        if (mode == MODE_TRASH) {
            String from = e.origin == null ? "?" : new File(e.origin).getParent();
            return "from " + from + "  ·  deleted " + DateUtils.getRelativeTimeSpanString(Trash.trashedAt(e));
        }
        String size = e.dir ? "Folder" : Formatter.formatShortFileSize(ctx, e.size);
        if (mode == MODE_SEARCH && e.where != null) return size + "  ·  in " + e.where;
        return size + "  ·  " + when;
    }

    private void loadThumb(Holder h, Entry e) {
        final String key = e.path();
        Bitmap cached = THUMBS.get(key);
        if (cached != null) { showThumb(h, cached); return; }
        if (NO_THUMB.contains(key)) return;
        THUMB_EXEC.execute(() -> {
            if (h.entry != e) return;                       // scrolled away before we got to it
            Bitmap b = null;
            try {
                Size sz = new Size(240, 240);
                b = e.kind == Kinds.IMAGE ? ThumbnailUtils.createImageThumbnail(e.file, sz, null)
                        : ThumbnailUtils.createVideoThumbnail(e.file, sz, null);
            } catch (Exception | OutOfMemoryError ignored) {
            }
            final Bitmap fb = b;
            if (fb == null) { synchronized (NO_THUMB) { NO_THUMB.add(key); } return; }
            THUMBS.put(key, fb);
            main.post(() -> { if (h.entry == e) showThumb(h, fb); });
        });
    }

    private static void showThumb(Holder h, Bitmap b) {
        h.icon.clearColorFilter();
        h.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        h.icon.setImageBitmap(b);
    }

    static void clearThumbs() { THUMBS.evictAll(); }

    final class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView detail;
        final ImageView check;
        Entry entry;

        Holder(View v) {
            super(v);
            icon = v.findViewById(R.id.icon);
            name = v.findViewById(R.id.name);
            detail = v.findViewById(R.id.detail);
            check = v.findViewById(R.id.check);
            v.setOnClickListener(x -> { int p = getBindingAdapterPosition(); if (p >= 0) listener.onOpen(p, items.get(p)); });
            v.setOnLongClickListener(x -> { int p = getBindingAdapterPosition(); if (p >= 0) listener.onOptions(p, items.get(p)); return true; });
            v.setOnFocusChangeListener((x, has) -> {
                int p = getBindingAdapterPosition();
                if (has && p >= 0) listener.onFocus(p, items.get(p));
                if (grid) { x.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(120).start(); }
                name.setSelected(has);   // marquee long names while focused
            });
        }
    }
}
