package app.tvfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

/** Small dialog helpers. Platform AlertDialogs are already fully D-pad navigable. */
final class Ui {
    interface TextResult { void accept(String text); }

    private Ui() {}

    static AlertDialog.Builder builder(Activity a) {
        return new AlertDialog.Builder(a, R.style.Dialog);
    }

    static void toast(Activity a, String msg) {
        Toast.makeText(a, msg, Toast.LENGTH_SHORT).show();
    }

    static void message(Activity a, String title, String msg) {
        builder(a).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show();
    }

    /** Text input with the IME opened at once. {@code selectEnd} = how much of the text to pre-select. */
    static void input(Activity a, String title, String initial, int selectEnd, String okLabel, TextResult result) {
        View v = a.getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText et = v.findViewById(R.id.input);
        et.setText(initial);
        et.setSelection(0, Math.max(0, Math.min(selectEnd, initial.length())));
        AlertDialog d = builder(a).setTitle(title).setView(v)
                .setPositiveButton(okLabel, (di, w) -> result.accept(et.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .create();
        et.setOnEditorActionListener((tv, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_DONE || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                return true;
            }
            return false;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        et.requestFocus();
        // Gboard on Google TV moves the cursor to the end when it attaches, so select again once it has.
        final int end = Math.max(0, Math.min(selectEnd, initial.length()));
        Runnable sel = () -> { if (et.getText().toString().equals(initial)) et.setSelection(0, end); };
        et.postDelayed(sel, 150);
        et.postDelayed(sel, 500);
    }
}
