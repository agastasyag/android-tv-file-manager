package app.tvfiles;

import android.app.Activity;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.util.DisplayMetrics;
import android.util.Size;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen image viewer. Left/Right: previous/next image in the folder. Up/Down: rotate. OK: show/hide info.
 * Images are decoded down to screen size (ImageDecoder sample size), so a 50 MP photo costs no more than a 4K frame;
 * EXIF orientation is applied by the decoder; animated GIF/WebP play.
 */
public class ImageViewerActivity extends Activity {
    static final String EXTRA_PATH = "path";

    private final List<File> images = new ArrayList<>();
    private int index;
    private int rotation;
    private ImageView image;
    private View info, loading;
    private TextView name, meta, error;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int gen;
    private int imgW, imgH;
    private final Runnable hideInfo = () -> info.animate().alpha(0f).setDuration(300).start();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_image);
        image = findViewById(R.id.image);
        info = findViewById(R.id.info);
        loading = findViewById(R.id.loading);
        name = findViewById(R.id.name);
        meta = findViewById(R.id.meta);
        error = findViewById(R.id.error);

        File f = new File(getIntent().getStringExtra(EXTRA_PATH));
        File[] sib = f.getParentFile() == null ? null : f.getParentFile().listFiles();
        if (sib != null) {
            for (File s : sib) if (!s.isDirectory() && !s.getName().startsWith(".") && Kinds.of(s.getName()) == Kinds.IMAGE) images.add(s);
            images.sort((a, b) -> Kinds.natural(a.getName(), b.getName()));
        }
        index = images.indexOf(f);
        if (index < 0) { images.add(0, f); index = 0; }
        image.requestFocus();
        show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        exec.shutdownNow();
        image.setImageDrawable(null);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (index < images.size() - 1) { index++; show(); } return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (index > 0) { index--; show(); } return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                rotation = (rotation + 270) % 360; applyRotation(); flashInfo(); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                rotation = (rotation + 90) % 360; applyRotation(); flashInfo(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                main.removeCallbacks(hideInfo);
                info.animate().alpha(info.getAlpha() > 0.5f ? 0f : 1f).setDuration(200).start();
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void flashInfo() {
        info.animate().alpha(1f).setDuration(150).start();
        main.removeCallbacks(hideInfo);
        main.postDelayed(hideInfo, 3000);
    }

    private void show() {
        final File f = images.get(index);
        final int g = ++gen;
        rotation = 0;
        image.setRotation(0);
        image.setScaleX(1f);
        image.setScaleY(1f);
        error.setVisibility(View.GONE);
        name.setText(f.getName());
        meta.setText((index + 1) + " / " + images.size() + "  ·  " + Formatter.formatShortFileSize(this, f.length()));
        flashInfo();
        main.postDelayed(() -> { if (g == gen && image.getDrawable() == null) loading.setVisibility(View.VISIBLE); }, 150);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int sw = Math.max(dm.widthPixels, 1), sh = Math.max(dm.heightPixels, 1);
        image.setImageDrawable(null);
        exec.execute(() -> {
            Drawable d = null;
            String err = null;
            final int[] dims = new int[2];
            try {
                d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(f), (decoder, inf, src) -> {
                    Size s = inf.getSize();
                    dims[0] = s.getWidth();
                    dims[1] = s.getHeight();
                    int sample = 1;
                    while (s.getWidth() / (sample * 2) >= sw && s.getHeight() / (sample * 2) >= sh) sample *= 2;
                    while (s.getWidth() / sample > 4096 || s.getHeight() / sample > 4096) sample *= 2;
                    decoder.setTargetSampleSize(sample);
                });
            } catch (Exception | OutOfMemoryError e) {
                err = "Can't show this image (" + e.getClass().getSimpleName() + ")";
            }
            final Drawable fd = d;
            final String fe = err;
            main.post(() -> {
                if (g != gen || isDestroyed()) return;
                loading.setVisibility(View.GONE);
                if (fd == null) { error.setText(fe); error.setVisibility(View.VISIBLE); return; }
                imgW = fd.getIntrinsicWidth();
                imgH = fd.getIntrinsicHeight();
                image.setImageDrawable(fd);
                if (fd instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) fd).start();
                meta.setText((index + 1) + " / " + images.size() + "  ·  " + dims[0] + " \u00D7 " + dims[1] + "  ·  "
                        + Formatter.formatShortFileSize(this, f.length()) + "  ·  \u25C0 \u25B6 browse  ·  \u25B2 \u25BC rotate");
            });
        });
    }

    private void applyRotation() {
        image.setRotation(rotation);
        float s = 1f;
        if ((rotation == 90 || rotation == 270) && imgW > 0 && imgH > 0) {
            float vw = image.getWidth(), vh = image.getHeight();
            float fitNormal = Math.min(vw / imgW, vh / imgH);
            float fitRotated = Math.min(vw / imgH, vh / imgW);
            s = fitRotated / fitNormal;
        }
        image.setScaleX(s);
        image.setScaleY(s);
    }
}
