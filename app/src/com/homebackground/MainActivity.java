package com.homebackground;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Html;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Background Changer: pick a picture from a USB drive, choose page 1, pages 2-3 or all
 * pages, set brightness and position, Apply. hb-apply (root, via NEMESIS) saves it and
 * rebuilds the LivePatch files; the head unit then restarts to show it.
 */
public class MainActivity extends Activity {
    // T_CCNC is a different home screen, not another page of the stock one: it is written as a
    // ccNC theme by bin/hb-ccnc and needs no LivePatch rebuild and no restart. See hb-ccnc.
    private static final int T_PAGE1 = 0, T_GRID = 1, T_ALL = 2, T_CCNC = 3;
    private static final String[] GROUP = {"p1", "grid", "all", "ccnc"};
    private static final String[] TARGET_NAME = {"page 1", "pages 2 and 3", "all pages", "the ccNC home screen"};
    private static final int PREVIEW_W = 960, PREVIEW_H = 360;
    private static final int MAX_PICTURES = 120;
    private static final int COLUMNS = 3;
    // Must finish before bin/hb-restart gives up waiting (WAIT=12 s there), so that
    // "Not now" still has time to land before the restart goes ahead.
    private static final long RESTART_IN_MS = 9200;
    private static final int BG = 0xff0e1216, PANEL = 0xff1a2026, ACCENT = 0xff4aa3c8, TEXT = 0xffd8d4d2, DIM = 0xff8c8784;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbsWork = Executors.newFixedThreadPool(2);
    private final Map<String, Bitmap> thumbs = new HashMap<>();
    /** The picture list, one entry per line: a Heading, a String note, or a File[] of COLUMNS pictures. */
    private final List<Object> rows = new ArrayList<>();

    private SharedPreferences prefs;
    private ListView list;
    private TextView status, now, previewHint;
    private ImageView preview;
    private RadioGroup targets;
    private SeekBar bright, pos;
    private Button apply, stock, rescan;
    private Adapter adapter;

    private ProgressDialog progress;    // the work-in-progress pop-up
    private CountDownTimer restartIn;   // counts down to the automatic restart

    private String selected;            // picture path
    private Bitmap previewSrc;          // selected picture, decoded for the preview (work thread only)
    private int previewGen;            // newest preview request
    private boolean busy;

    // ---------------------------------------------------------------- layout

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        return b;
    }

    private SeekBar slider(int max, int value) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(value);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) { if (user) schedulePreview(); }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) { saveSliders(); }
        });
        return s;
    }

    private LinearLayout row(String label, View v) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(label, 17, TEXT);
        r.addView(t, new LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(v, new LinearLayout.LayoutParams(0, dp(44), 1));
        return r;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("bg", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        // Left: the built-in pictures, then the ones on the USB drive.
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Pictures", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        rescan = button("Rescan USB");
        rescan.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { scan(); } });
        head.addView(rescan);
        left.addView(head);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setPadding(0, 0, dp(12), 0);
        adapter = new Adapter();
        list.setAdapter(adapter);
        left.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // Right: preview and controls. Only the controls scroll: the buttons sit below them,
        // outside the scroller, so they are always whole however little height there is.
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL);
        panel.setPadding(dp(16), dp(10), dp(16), dp(8));
        ScrollView scroll = new ScrollView(this);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(right);
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        FrameLayout pv = new FrameLayout(this);
        pv.setBackgroundColor(0xff000000);
        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_XY);
        pv.addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewHint = text("Pick a picture on the left", 18, DIM);
        previewHint.setGravity(Gravity.CENTER);
        pv.addView(previewHint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout top = new LinearLayout(this);
        top.addView(pv, new LinearLayout.LayoutParams(dp(400), dp(150)));
        now = text("", 13, DIM);
        now.setPadding(dp(12), 0, 0, 0);
        top.addView(now, new LinearLayout.LayoutParams(0, dp(150), 1));
        right.addView(top);

        targets = new RadioGroup(this);
        targets.setOrientation(RadioGroup.HORIZONTAL);
        String[] labels = {"Page 1", "Pages 2 & 3", "All pages", "ccNC home"};
        for (int i = 0; i < labels.length; i++) {
            RadioButton b = new RadioButton(this);
            b.setId(100 + i);
            b.setText(labels[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            b.setTextColor(TEXT);
            b.setPadding(0, 0, dp(20), 0);
            targets.addView(b);
        }
        targets.check(100 + prefs.getInt("target", T_ALL));
        targets.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() { @Override public void onCheckedChanged(RadioGroup g, int id) {
            prefs.edit().putInt("target", target()).apply();
            syncButtons();
            schedulePreview();
        } });
        targets.setPadding(0, dp(8), 0, dp(4));
        // Four choices no longer fit the panel across: scroll rather than clip the last one.
        HorizontalScrollView targetScroll = new HorizontalScrollView(this);
        targetScroll.setHorizontalScrollBarEnabled(false);
        targetScroll.addView(targets);
        right.addView(targetScroll);

        bright = slider(65, prefs.getInt("bright", 38) - 15);   // 15 %..80 %
        pos = slider(100, prefs.getInt("pos", 45));
        right.addView(row("Brightness", bright));
        right.addView(row("Position", pos));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(0, dp(6), 0, dp(4));
        apply = button("Apply");
        apply.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { confirmApply(); } });
        stock = button("Restore stock");
        stock.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { confirmStock(); } });
        buttons.addView(apply, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        buttons.addView(stock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        panel.addView(buttons);

        status = text("Nothing changes until you tap Apply.", 15, TEXT);
        panel.addView(status);

        root.addView(panel, new LinearLayout.LayoutParams(dp(584), ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        showNow();
        syncButtons();
        setBusy(false);
        scan();
    }

    /** The second button means "put the firmware's picture back" for the stock home, but
     *  "take my theme out of ccNC" for the ccNC one. Say which. */
    private void syncButtons() {
        stock.setText(isCcnc(target()) ? "Remove from ccNC" : "Restore stock");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (restartIn != null) { restartIn.cancel(); restartIn = null; }
        if (progress != null && progress.isShowing()) {
            try { progress.dismiss(); } catch (Throwable ignored) { /* window already gone */ }
        }
        progress = null;
        work.shutdownNow();
        thumbsWork.shutdownNow();
    }

    private int target() {
        int id = targets.getCheckedRadioButtonId() - 100;
        return id >= T_PAGE1 && id <= T_CCNC ? id : T_ALL;
    }

    private float brightness() { return (bright.getProgress() + 15) / 100f; }
    private float focus() { return pos.getProgress() / 100f; }

    private void saveSliders() {
        prefs.edit().putInt("bright", bright.getProgress() + 15).putInt("pos", pos.getProgress()).apply();
    }

    private void setBusy(boolean b) {
        busy = b;
        apply.setEnabled(!b && selected != null);
        stock.setEnabled(!b);
        rescan.setEnabled(!b);
    }

    /** Progress text: into the pop-up while it is up, otherwise the status line. */
    private void say(final String s) {
        ui.post(new Runnable() { @Override public void run() {
            if (progress != null && progress.isShowing()) progress.setMessage(s);
            else status.setText(s);
        } });
    }

    /** Raise the modal pop-up that shows what the app is doing. Safe from any thread. */
    private void showProgress(final String s) {
        ui.post(new Runnable() { @Override public void run() {
            if (isFinishing()) return;
            if (progress == null) {
                progress = new ProgressDialog(MainActivity.this);
                progress.setProgressStyle(ProgressDialog.STYLE_SPINNER);
                progress.setCancelable(false);           // the work can't be called back
                progress.setCanceledOnTouchOutside(false);
                progress.setTitle("G70 Background Changer");
            }
            progress.setMessage(s);
            if (!progress.isShowing()) progress.show();
        } });
    }

    private void hideProgress() {
        ui.post(new Runnable() { @Override public void run() {
            if (progress != null && progress.isShowing()) {
                try { progress.dismiss(); } catch (Throwable ignored) { /* window already gone */ }
            }
        } });
    }

    // ---------------------------------------------------------------- what is on screen

    /** Boot time in wall-clock ms: changes on every restart. */
    private static long bootId() {
        return (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60000;
    }

    private static String nowLine(String where, String what) {
        int n = what.length();
        if (n > 20) what = what.substring(0, 11) + "\u2026" + what.substring(n - 8);
        return where + ":<br><font color='#d8d4d2'>" + TextUtils.htmlEncode(what) + "</font><br>";
    }

    private void showNow() {
        String p1 = prefs.getString("now_p1", "the package's sky");
        String g = prefs.getString("now_grid", "the package's sky");
        String c = prefs.getString("now_ccnc", "not set");
        boolean pending = prefs.getLong("applied_boot", -1) == bootId();
        // Beside the preview, so it is narrow: one line per name, however long the file name is.
        now.setText(Html.fromHtml(nowLine("Page 1", p1) + nowLine("Pages 2 and 3", g) + nowLine("ccNC home", c)
                + (pending ? "(shows after restart)" : "")));
    }

    private void remember(int t, String what) {
        SharedPreferences.Editor e = prefs.edit();
        if (t == T_CCNC) {
            // No restart on this path, so no applied_boot and no "restarting" note.
            e.putString("now_ccnc", "stock".equals(what) ? "not set" : what).commit();
            return;
        }
        if (t != T_GRID) e.putString("now_p1", what);
        if (t != T_PAGE1) e.putString("now_grid", what);
        e.putLong("applied_boot", bootId()).commit();   // not apply(): a restart follows at once
    }

    // ---------------------------------------------------------------- finding pictures

    private static boolean isPicture(String name) {
        String n = name.toLowerCase(Locale.US);
        return !n.startsWith(".") && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".bmp"));
    }

    private static String canonical(File f) {
        try {
            return f.getCanonicalPath();
        } catch (IOException e) {
            return f.getAbsolutePath();
        }
    }

    private static final List<String> SKIP = Arrays.asList("emulated", "self", "shell", "asec", "obb", "secure",
            "legacy", "user", "runtime", "fuse", "media_rw", "sdcard", "sdcard0");

    private void addFrom(File dir, Map<String, File> found) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File f : files) {
            if (found.size() >= MAX_PICTURES) return;
            if (f.isFile() && isPicture(f.getName()) && f.canRead()) {
                found.put(f.getName() + "/" + f.length(), f);   // same file seen through two mounts: once
            }
        }
    }

    private void addVolume(File v, Map<String, File> found, String internal, List<String> seen) {
        if (!v.isDirectory() || !v.canRead() || SKIP.contains(v.getName())) return;
        String c = canonical(v);
        if (c.equals(internal) || seen.contains(c)) return;
        seen.add(c);
        for (String b : new String[] {"Backgrounds", "backgrounds", "BACKGROUNDS"}) {
            File d = new File(v, b);
            if (d.isDirectory()) addFrom(d, found);
        }
        addFrom(v, found);
    }

    /**
     * The pictures that ship with the package, in their own section so there is always something
     * to choose without a USB drive. They live in the installed package's files/wallpapers,
     * which is root-owned but world-readable (drwxr-xr-x), so this app reads them directly
     * and needs no root and no copy into the cache.
     */
    private List<File> scanBuiltIn() {
        Map<String, File> found = new LinkedHashMap<>();
        addFrom(new File(Root.PKG, "files/wallpapers"), found);
        return new ArrayList<>(found.values());
    }

    /** Pictures at the top of each USB drive and in its Backgrounds folder. */
    private List<File> scanDirect() {
        Map<String, File> found = new LinkedHashMap<>();
        String internal = canonical(Environment.getExternalStorageDirectory());
        List<String> seen = new ArrayList<>();
        for (String base : new String[] {"/storage", "/mnt/media_rw", "/mnt"}) {
            File[] vols = new File(base).listFiles();
            if (vols == null) continue;
            for (File v : vols) {
                addVolume(v, found, internal, seen);
                File[] inner = v.isDirectory() && !SKIP.contains(v.getName()) ? v.listFiles() : null;
                if (inner != null) for (File i : inner) if (i.isDirectory()) addVolume(i, found, internal, seen);
            }
        }
        return new ArrayList<>(found.values());
    }

    /** When the drive is not readable by apps: root copies the pictures into our cache. */
    private List<File> scanWithRoot() {
        File dest = new File(getCacheDir(), "usb");
        File[] old = dest.listFiles();
        if (old != null) for (File f : old) f.delete();
        if (!dest.isDirectory() && !dest.mkdirs()) return new ArrayList<>();
        Root.run("sh " + Root.PKG + "/bin/hb-usbcopy " + Root.q(dest.getAbsolutePath()) + " " + android.os.Process.myUid(), null);
        Map<String, File> found = new LinkedHashMap<>();
        addFrom(dest, found);
        return new ArrayList<>(found.values());
    }

    private void scan() {
        if (busy) return;
        setBusy(true);
        final boolean first = rows.isEmpty();
        if (first) showRows(new ArrayList<File>(), new ArrayList<File>(), "Looking for pictures...");
        work.execute(new Runnable() { @Override public void run() {
            final List<File> builtIn = scanBuiltIn();
            // The built-in pictures need no USB drive and no root: show them straight away.
            if (first) ui.post(new Runnable() { @Override public void run() {
                showRows(builtIn, new ArrayList<File>(), "Looking for pictures on USB...");
            } });
            List<File> direct = scanDirect();
            final List<File> usb = direct.isEmpty() ? scanWithRoot() : direct;
            ui.post(new Runnable() { @Override public void run() {
                showRows(builtIn, usb, "No USB pictures found. Put JPG or PNG pictures in a folder called "
                        + "Backgrounds on a USB drive (or at its top level), plug it in, then tap Rescan USB.");
                setBusy(false);
            } });
        } });
    }

    /** A section title in the picture list. */
    private static final class Heading {
        final String title;
        Heading(String title) { this.title = title; }
    }

    private void showRows(List<File> builtIn, List<File> usb, String noUsb) {
        rows.clear();
        if (!builtIn.isEmpty()) {
            rows.add(new Heading("Included with the app"));
            addPictureRows(builtIn);
        }
        rows.add(new Heading("On USB"));
        if (usb.isEmpty()) rows.add(noUsb); else addPictureRows(usb);
        adapter.notifyDataSetChanged();
    }

    private void addPictureRows(List<File> files) {
        for (int i = 0; i < files.size(); i += COLUMNS) {
            File[] line = new File[COLUMNS];   // the last line may end in nulls
            for (int c = 0; c < COLUMNS && i + c < files.size(); c++) line[c] = files.get(i + c);
            rows.add(line);
        }
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int i) { return false; }   // the pictures take the taps, not the line

        @Override public int getItemViewType(int i) {
            Object o = rows.get(i);
            return o instanceof Heading ? 0 : o instanceof String ? 1 : 2;
        }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Heading) {
                TextView t = (TextView) convert;
                if (t == null) {
                    t = text("", 17, ACCENT);
                    t.setTypeface(Typeface.DEFAULT_BOLD);
                    t.setPadding(dp(3), dp(8), 0, dp(4));
                }
                t.setText(((Heading) o).title);
                return t;
            }
            if (o instanceof String) {
                TextView t = (TextView) convert;
                if (t == null) {
                    t = text("", 16, DIM);
                    t.setPadding(dp(3), dp(4), dp(16), dp(8));
                }
                t.setText((String) o);
                return t;
            }
            LinearLayout line = (LinearLayout) convert;
            if (line == null) {
                line = new LinearLayout(MainActivity.this);
                line.setPadding(0, 0, 0, dp(6));
                for (int c = 0; c < COLUMNS; c++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(112), 1);
                    if (c > 0) lp.leftMargin = dp(8);
                    line.addView(newCell(), lp);
                }
            }
            File[] files = (File[]) o;
            for (int c = 0; c < COLUMNS; c++) bindCell((FrameLayout) line.getChildAt(c), files[c]);
            return line;
        }

        private FrameLayout newCell() {
            FrameLayout cell = new FrameLayout(MainActivity.this);
            cell.setPadding(dp(3), dp(3), dp(3), dp(3));
            ImageView img = new ImageView(MainActivity.this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackgroundColor(0xff20262c);
            cell.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            TextView name = text("", 13, 0xffffffff);
            name.setBackgroundColor(0x99000000);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setPadding(dp(6), dp(2), dp(6), dp(2));
            cell.addView(name, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
            return cell;
        }

        private void bindCell(FrameLayout cell, File f) {
            final ImageView img = (ImageView) cell.getChildAt(0);
            if (f == null) {
                cell.setVisibility(View.INVISIBLE);   // keeps its width, so the others stay in line
                cell.setOnClickListener(null);
                img.setTag(null);
                img.setImageBitmap(null);
                return;
            }
            final String path = f.getAbsolutePath();
            cell.setVisibility(View.VISIBLE);
            cell.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { select(path); } });
            ((TextView) cell.getChildAt(1)).setText(f.getName());
            cell.setBackgroundColor(path.equals(selected) ? ACCENT : 0);
            img.setTag(path);
            Bitmap t = thumbs.get(path);
            img.setImageBitmap(t);
            if (t == null && !thumbs.containsKey(path)) {
                thumbs.put(path, null);
                thumbsWork.execute(new Runnable() { @Override public void run() {
                    Bitmap b = null;
                    try {
                        Bitmap d = Renderer.decode(path, dp(176), dp(106));
                        if (d != null) {
                            float s = Math.max((float) dp(176) / d.getWidth(), (float) dp(106) / d.getHeight());
                            b = Bitmap.createScaledBitmap(d, Math.max(1, Math.round(d.getWidth() * s)),
                                    Math.max(1, Math.round(d.getHeight() * s)), true);
                            if (b != d) d.recycle();
                        }
                    } catch (Throwable e) {
                        b = null;
                    }
                    final Bitmap done = b;
                    ui.post(new Runnable() { @Override public void run() {
                        thumbs.put(path, done);
                        if (path.equals(img.getTag())) img.setImageBitmap(done);
                    } });
                } });
            }
        }
    }

    // ---------------------------------------------------------------- preview

    private void select(final String path) {
        if (busy) return;
        selected = path;
        adapter.notifyDataSetChanged();
        setBusy(false);
        previewHint.setText("Loading...");
        previewHint.setVisibility(View.VISIBLE);
        final int gen = ++previewGen;
        work.execute(new Runnable() { @Override public void run() {
            Bitmap old = previewSrc;
            previewSrc = null;
            if (old != null) old.recycle();
            try {
                previewSrc = Renderer.decode(path, PREVIEW_W, PREVIEW_H);
            } catch (Throwable e) {
                previewSrc = null;
            }
            if (previewSrc == null) {
                ui.post(new Runnable() { @Override public void run() {
                    if (gen != previewGen) return;
                    previewHint.setText("This picture cannot be read");
                    preview.setImageBitmap(null);
                    selected = null;
                    setBusy(false);
                } });
                return;
            }
            ui.post(new Runnable() { @Override public void run() { schedulePreview(); } });
        } });
    }

    private final Runnable renderPreview = new Runnable() {
        @Override public void run() {
            if (selected == null) return;
            final int gen = ++previewGen;
            final float b = brightness(), f = focus();
            final int t = target();
            work.execute(new Runnable() { @Override public void run() {
                if (gen != previewGen || previewSrc == null) return;
                Bitmap r = Renderer.render(previewSrc, PREVIEW_W, PREVIEW_H, f, b);
                markStatusBar(r, t);
                ui.post(new Runnable() { @Override public void run() {
                    if (gen != previewGen) { r.recycle(); return; }
                    preview.setImageBitmap(r);
                    previewHint.setVisibility(View.GONE);
                } });
            } });
        }
    };

    private void schedulePreview() {
        ui.removeCallbacks(renderPreview);
        ui.postDelayed(renderPreview, 120);
    }

    /** Pages 2-3 start under the status bar: show where. ccNC uses the whole 1920x720, like page 1. */
    private static void markStatusBar(Bitmap r, int target) {
        if (target == T_PAGE1 || target == T_CCNC) return;
        Canvas c = new Canvas(r);
        float y = r.getHeight() * Renderer.STATUS / (float) Renderer.H;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(r.getHeight() / 16f);
        if (target == T_GRID) {
            p.setColor(0xe0000000);
            c.drawRect(0, 0, r.getWidth(), y, p);
            p.setColor(0xff8c8784);
            c.drawText("status bar (not part of pages 2 and 3)", y * 0.4f, y * 0.65f, p);
        } else {
            p.setColor(0x80ffffff);
            p.setStrokeWidth(2);
            for (float x = 0; x < r.getWidth(); x += 16) c.drawLine(x, y, x + 8, y, p);
            p.setColor(0xc0ffffff);
            c.drawText("pages 2 and 3 start below this line", y * 0.4f, y + p.getTextSize() * 1.2f, p);
        }
    }

    // ---------------------------------------------------------------- apply

    private void confirmApply() {
        if (selected == null || busy) return;
        final int t = target();
        final String path = selected;
        final String name = new File(path).getName();
        new AlertDialog.Builder(this)
                .setTitle("Apply background")
                .setMessage("Put " + name + " on " + TARGET_NAME[t] + "?\n\n"
                        + (isCcnc(t)
                           ? "This adds it to ccNC as a theme called My Background. Nothing is "
                             + "rebuilt and the unit does not restart.\n\nThe first time, pick it in "
                             + "ccNC Settings > Screen Theme > ccNC Theme. After that it updates in place."
                           : "The head unit restarts itself to show it (about 2 minutes). Stay parked."))
                .setPositiveButton("Apply", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { apply(path, name, t); } })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * This screen used to disappear partway through any change to pages 2-3, and said so
     * up front. It no longer does, so the warning is gone.
     *
     * Pages 2-3 live in framework-res.apk, which every app on the unit has mapped. When
     * LivePatch swapped it live it ran maps_users(target, SIGKILL) and killed all of them,
     * this app included - the "crash after applying a background". bin/hb-apply now runs
     * the repair with NEMESIS_JOB set, which takes lp_swap_add()'s early return: the mount
     * is left alone and boot-apply picks the new files up at the restart that follows
     * anyway. Nothing is killed. See the comment in bin/hb-apply for the whole story.
     *
     * Confirmed on the car 2026-12-24 with a pages-2-3 apply: the NEMESIS log shows
     * "framework-res.apk changed; reboot to apply" and "job home.background asked for
     * reboot; deferred", and this screen stayed up through the full 9 s countdown.
     */

    /** The ccNC home screen is a theme, not a patched apk: nothing is rebuilt and nothing restarts. */
    private static boolean isCcnc(int t) {
        return t == T_CCNC;
    }

    private void confirmStock() {
        if (busy) return;
        final int t = target();
        new AlertDialog.Builder(this)
                .setTitle(isCcnc(t) ? "Remove the ccNC theme" : "Restore stock")
                .setMessage(isCcnc(t)
                        ? "Remove the My Background theme from ccNC?\n\nccNC goes back to whichever of "
                          + "its own themes you pick in Settings > Screen Theme. Nothing restarts."
                        : "Put the original Genesis background back on " + TARGET_NAME[t] + "?\n\n"
                          + "The head unit restarts itself to show it.")
                .setPositiveButton(isCcnc(t) ? "Remove" : "Restore", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { runApply(t, isCcnc(t) ? "remove" : "stock", null, "stock"); } })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void apply(final String path, final String name, final int t) {
        setBusy(true);
        showProgress("Preparing the picture...");
        final float b = brightness(), f = focus();
        saveSliders();
        work.execute(new Runnable() { @Override public void run() {
            File stage = new File(getFilesDir(), "stage");
            try {
                say("Preparing the picture...");
                Bitmap src = Renderer.decode(path, Renderer.W, Renderer.H);
                if (src == null) throw new IOException("this picture cannot be read");
                Bitmap full = Renderer.render(src, Renderer.W, Renderer.H, f, b);
                src.recycle();
                File[] old = stage.listFiles();
                if (old != null) for (File o : old) o.delete();
                if (!stage.isDirectory() && !stage.mkdirs()) throw new IOException("cannot create " + stage);
                say("Saving the picture...");
                if (isCcnc(t)) {
                    Renderer.writeWallpaper(full, stage);
                } else {
                    Renderer.write(full, stage, t != T_GRID, t != T_PAGE1);
                }
                full.recycle();
            } catch (Throwable e) {
                final String m = e instanceof OutOfMemoryError ? "the picture is too large" : e.getMessage();
                hideProgress();
                ui.post(new Runnable() { @Override public void run() { failed(m); setBusy(false); } });
                return;
            }
            runRoot(t, "set", stage.getAbsolutePath(), name);
        } });
    }

    private void runApply(final int t, final String action, final String stage, final String what) {
        setBusy(true);
        showProgress("stock".equals(action) ? "Putting the stock background back..."
                : "remove".equals(action) ? "Removing the theme from ccNC..." : "Working...");
        work.execute(new Runnable() { @Override public void run() { runRoot(t, action, stage, what); } });
    }

    /** Work thread. */
    private void runRoot(final int t, String action, String stage, final String what) {
        // Often the last thing shown: this screen is killed partway through a change that
        // touches framework-res.apk. See closingNote().
        say(isCcnc(t) ? "Writing the theme into ccNC..."
                : t == T_PAGE1
                ? "Rebuilding the home screen files. This takes a minute..."
                : "Rebuilding the home screen files. This takes a few minutes.\n\n"
                  + "The unit restarts by itself when it is done.");
        // The ccNC path has its own script: no LivePatch rebuild, so no page group argument.
        String cmd = isCcnc(t)
                ? "sh " + Root.PKG + "/bin/hb-ccnc " + action + (stage != null ? " " + Root.q(stage) : "")
                : "sh " + Root.PKG + "/bin/hb-apply " + GROUP[t] + " " + action + (stage != null ? " " + Root.q(stage) : "");
        final Root.Result r = Root.run(cmd, new Root.Lines() { @Override public void line(String line) {
            String s = line.trim();
            if (s.length() > 0 && !s.startsWith("HB_")) say(s);
        } });
        hideProgress();
        ui.post(new Runnable() { @Override public void run() {
            setBusy(false);
            if (r.last.startsWith("HB_OK")) {
                remember(t, what);
                showNow();
                if (isCcnc(t)) ccncDone("stock".equals(what)); else autoRestart();
            } else {
                failed(r.last.startsWith("HB_FAIL ") ? r.last.substring(8) : r.last);
            }
        } });
    }

    private void failed(String why) {
        hideProgress();
        status.setText("Not applied: " + why);
        new AlertDialog.Builder(this)
                .setTitle("Not applied")
                .setMessage(why + "\n\nThe home screen keeps its current background.")
                .setPositiveButton("OK", null)
                .show();
    }

    /**
     * ccNC reads its themes from disk and was told by broadcast, so there is nothing to
     * rebuild and nothing to restart. All that is left is the one manual step: the theme
     * has to be chosen once in ccNC's own settings. Later applies reuse the same theme id,
     * so they just replace the picture under the already-chosen theme.
     */
    private void ccncDone(boolean removed) {
        if (isFinishing()) return;
        if (removed) {
            status.setText("Removed from ccNC.");
            return;
        }
        status.setText("Added to ccNC as My Background.");
        new AlertDialog.Builder(this)
                .setTitle("Added to ccNC")
                .setMessage("Your picture is in ccNC as a theme called My Background.\n\n"
                        + "If this is the first time, open ccNC Settings > Screen Theme > ccNC Theme "
                        + "and pick My Background. Once it is picked, changing the picture here "
                        + "updates it straight away.\n\n"
                        + "If ccNC still shows the old picture, switch to another theme and back.")
                .setPositiveButton("OK", null)
                .show();
    }

    /**
     * The restart itself belongs to bin/hb-restart, which bin/hb-apply has already
     * started as root by the time we get here. This screen is killed during the
     * rebuild on nearly every apply, so a restart driven from here would simply not
     * happen - and for a long time it did not. All this does is show what is about
     * to happen and offer a way out, which only works while the app is still alive.
     */
    private void autoRestart() {
        if (isFinishing()) return;          // the restart is already under way as root
        status.setText("Done. Restarting the head unit...");
        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Restarting")
                .setMessage("")
                .setCancelable(false)
                .setNegativeButton("Not now", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) {
                        if (restartIn != null) { restartIn.cancel(); restartIn = null; }
                        cancelRestart();
                    }
                })
                .show();
        restartIn = new CountDownTimer(RESTART_IN_MS, 1000) {
            @Override public void onTick(long left) {
                d.setMessage("The new background shows after the head unit restarts (about 2 minutes).\n\n"
                        + "Restarting in " + ((left + 999) / 1000) + "...");
            }
            @Override public void onFinish() {
                restartIn = null;
                try { d.dismiss(); } catch (Throwable ignored) { /* window already gone */ }
                status.setText("Restarting the head unit...");
            }
        }.start();
    }

    /** Tell bin/hb-restart to stand down. It waits a little longer than the count above. */
    private void cancelRestart() {
        status.setText("Done. The new background shows after the head unit restarts.");
        // Its own thread: `work` is shut down in onDestroy, and this must still get out.
        new Thread(new Runnable() { @Override public void run() {
            Root.run("touch /data/nemesis/home-background/no-restart", null);
        } }, "cancel-restart").start();
    }
}
