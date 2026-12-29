package app.tvfiles;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * RecyclerView that keeps D-pad focus inside the list while scrolling. Plain RecyclerView lets focus jump to
 * the sidebar or toolbar when the next row is not laid out yet (holding Down on a long list), or wrap
 * across grid rows on Right; here Down/Up/Right always go to the neighbouring item, scrolling first if needed.
 */
public class TvRecyclerView extends RecyclerView {
    /** Where Up from the top row goes (the toolbar button last used); null = nearest view. */
    interface UpTarget { View get(); }
    UpTarget upTarget;

    public TvRecyclerView(Context c) { super(c); }
    public TvRecyclerView(Context c, AttributeSet a) { super(c, a); }
    public TvRecyclerView(Context c, AttributeSet a, int s) { super(c, a, s); }

    @Override
    public View focusSearch(View focused, int direction) {
        View item = findContainingItemView(focused);
        Adapter<?> adapter = getAdapter();
        if (item == null || adapter == null) return super.focusSearch(focused, direction);
        int pos = getChildAdapterPosition(item);
        int count = adapter.getItemCount();
        if (pos == NO_POSITION) return super.focusSearch(focused, direction);
        int span = getLayoutManager() instanceof GridLayoutManager ? ((GridLayoutManager) getLayoutManager()).getSpanCount() : 1;
        int target;
        switch (direction) {
            case FOCUS_DOWN:
                target = pos + span;
                if (target >= count) {
                    // Last, partial row of a grid: drop to its last item. Otherwise stay put at the bottom.
                    if (span > 1 && pos / span < (count - 1) / span) target = count - 1; else return focused;
                }
                break;
            case FOCUS_UP:
                target = pos - span;
                if (target < 0) {                                                  // up into the toolbar
                    View t = upTarget == null ? null : upTarget.get();
                    return t != null ? t : super.focusSearch(focused, direction);
                }
                break;
            case FOCUS_RIGHT:
                if (span == 1 || pos % span == span - 1 || pos == count - 1) return focused;
                target = pos + 1;
                break;
            case FOCUS_LEFT:
                if (span == 1 || pos % span == 0) return super.focusSearch(focused, direction);   // to the sidebar
                target = pos - 1;
                break;
            default:
                return super.focusSearch(focused, direction);
        }
        ViewHolder vh = findViewHolderForAdapterPosition(target);
        if (vh != null) return vh.itemView;
        final int t = target;
        stopScroll();
        scrollToPosition(t);
        post(() -> {
            ViewHolder h = findViewHolderForAdapterPosition(t);
            if (h != null) h.itemView.requestFocus();
        });
        return focused;
    }

    /** Scrolls to {@code pos} and focuses it once it is laid out. */
    void focusPosition(int pos) {
        if (getAdapter() == null || getAdapter().getItemCount() == 0) return;
        pos = Math.max(0, Math.min(pos, getAdapter().getItemCount() - 1));
        ViewHolder vh = findViewHolderForAdapterPosition(pos);
        if (vh != null) { vh.itemView.requestFocus(); return; }
        scrollToPosition(pos);
        final int p = pos;
        post(() -> {
            ViewHolder h = findViewHolderForAdapterPosition(p);
            if (h != null) h.itemView.requestFocus();
            else postDelayed(() -> { ViewHolder h2 = findViewHolderForAdapterPosition(p); if (h2 != null) h2.itemView.requestFocus(); }, 50);
        });
    }
}
