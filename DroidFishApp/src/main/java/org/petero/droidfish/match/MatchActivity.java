package org.petero.droidfish.match;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.petero.droidfish.ChessBoardPlay;
import org.petero.droidfish.R;
import org.petero.droidfish.engine.EngineUtil;

import com.kalab.chess.enginesupport.ChessEngine;
import com.kalab.chess.enginesupport.ChessEngineResolver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Screen for running a match between two UCI engines. */
public class MatchActivity extends Activity {
    private static final int BG = 0xFF14142B;
    private static final int FG = 0xFFE8E8F5;
    private static final int DIM = 0xFF9A9AB8;

    /** Kept in a static field so the match survives leaving and re-entering the screen. */
    private static MatchRunner runner = null;

    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private LinearLayout settingsPanel, runPanel;
    private Button btnA, btnB, btnStart, btnStop;
    private EditText etThreadsA, etHashA, etThreadsB, etHashB;
    private EditText etMin, etInc, etGames, etOverhead;
    private CheckBox cbOpenings, cbBookA, cbBookB;
    private Button btnBook;
    private EditText etBookMoves;
    private String bookFile = "";

    private ChessBoardPlay board;
    private TextView tvTop, tvBottom, tvStatus, tvInfo, tvMoves, tvLog;

    private String engA = "", engB = "";
    private long shownVersion = -1;
    private boolean polling = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.match_menu);
        prefs = getSharedPreferences("match", MODE_PRIVATE);
        engA = prefs.getString("engA", "");
        engB = prefs.getString("engB", "");
        bookFile = prefs.getString("book", "");
        buildUi();
        if (runner != null)
            showRunPanel();
        else
            showSettingsPanel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (runner != null)
            startPolling();
    }

    @Override
    protected void onPause() {
        super.onPause();
        polling = false;
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold)
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private EditText field(String hint, String value, boolean decimal) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(FG);
        et.setHintTextColor(DIM);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        return et;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private void addCell(LinearLayout row, View v) {
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private LinearLayout labeled(String label, EditText et) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(4), 0, dp(4), 0);
        c.addView(text(label, 12, DIM, false));
        c.addView(et);
        return c;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(12), dp(12), dp(24));
        sv.addView(root);

        // ---- settings panel
        settingsPanel = new LinearLayout(this);
        settingsPanel.setOrientation(LinearLayout.VERTICAL);
        root.addView(settingsPanel);

        settingsPanel.addView(text("Матч движков", 22, FG, true));
        settingsPanel.addView(text("Движки играют по очереди, цвета меняются каждую партию.", 13, DIM, false));

        btnA = new Button(this);
        btnA.setAllCaps(false);
        btnA.setOnClickListener(v -> showPicker(true, ""));
        settingsPanel.addView(btnA);
        LinearLayout ra = row();
        etThreadsA = field("как в DroidFish", prefs.getString("thrA", ""), false);
        etHashA = field("128", prefs.getString("hashA", ""), false);
        addCell(ra, labeled("A: потоки", etThreadsA));
        addCell(ra, labeled("A: хэш, МБ", etHashA));
        settingsPanel.addView(ra);

        btnB = new Button(this);
        btnB.setAllCaps(false);
        btnB.setOnClickListener(v -> showPicker(false, ""));
        settingsPanel.addView(btnB);
        LinearLayout rb = row();
        etThreadsB = field("как в DroidFish", prefs.getString("thrB", ""), false);
        etHashB = field("128", prefs.getString("hashB", ""), false);
        addCell(rb, labeled("B: потоки", etThreadsB));
        addCell(rb, labeled("B: хэш, МБ", etHashB));
        settingsPanel.addView(rb);

        settingsPanel.addView(text("Контроль времени (на партию каждому)", 14, FG, true));
        LinearLayout rt = row();
        etMin = field("1", prefs.getString("min", "1"), true);
        etInc = field("3", prefs.getString("inc", "3"), true);
        addCell(rt, labeled("минут", etMin));
        addCell(rt, labeled("добавка, сек", etInc));
        settingsPanel.addView(rt);

        LinearLayout rg = row();
        etGames = field("10", prefs.getString("games", "10"), false);
        etOverhead = field("100", prefs.getString("ovh", "100"), false);
        addCell(rg, labeled("партий", etGames));
        addCell(rg, labeled("запас на ход, мс", etOverhead));
        settingsPanel.addView(rg);

        settingsPanel.addView(text("Дебютная книга", 14, FG, true));
        btnBook = new Button(this);
        btnBook.setAllCaps(false);
        btnBook.setOnClickListener(v -> showBookPicker());
        settingsPanel.addView(btnBook);
        LinearLayout rk = row();
        cbBookA = new CheckBox(this);
        cbBookA.setText("A: по книге");
        cbBookA.setTextColor(FG);
        cbBookA.setChecked(prefs.getBoolean("bookA", false));
        cbBookB = new CheckBox(this);
        cbBookB.setText("B: по книге");
        cbBookB.setTextColor(FG);
        cbBookB.setChecked(prefs.getBoolean("bookB", false));
        addCell(rk, cbBookA);
        addCell(rk, cbBookB);
        settingsPanel.addView(rk);
        etBookMoves = field("12", prefs.getString("bookN", "12"), false);
        settingsPanel.addView(labeled("книга до хода №", etBookMoves));

        cbOpenings = new CheckBox(this);
        cbOpenings.setText("Разные дебюты (каждый дебют играется дважды, цвета меняются)");
        cbOpenings.setTextColor(FG);
        cbOpenings.setChecked(prefs.getBoolean("open", true));
        settingsPanel.addView(cbOpenings);

        settingsPanel.addView(text("Пока идёт матч, держи экран включённым и приложение открытым. "
                + "Анализ в основном окне лучше выключить, иначе он отнимает процессор. "
                + "Партии сохраняются в DroidFish/pgn.", 12, DIM, false));

        btnStart = new Button(this);
        btnStart.setText("Начать матч");
        btnStart.setOnClickListener(v -> startMatch());
        settingsPanel.addView(btnStart);

        // ---- running panel
        runPanel = new LinearLayout(this);
        runPanel.setOrientation(LinearLayout.VERTICAL);
        root.addView(runPanel);

        tvTop = text("", 16, FG, true);
        tvBottom = text("", 16, FG, true);
        board = new ChessBoardPlay(this, null) {
            @Override
            protected int getMaxHeightPercentage() {
                return 100;
            }

            @Override
            protected int getMaxWidthPercentage() {
                return 100;
            }
        };
        board.setDrawSquareLabels(true);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int size = Math.min(dm.widthPixels - dp(24), (int) (dm.heightPixels * 0.55));

        runPanel.addView(tvTop);
        runPanel.addView(board, new LinearLayout.LayoutParams(size, size));
        runPanel.addView(tvBottom);

        tvStatus = text("", 15, FG, true);
        tvStatus.setPadding(0, dp(8), 0, 0);
        runPanel.addView(tvStatus);
        tvInfo = text("", 13, DIM, false);
        tvInfo.setTypeface(Typeface.MONOSPACE);
        runPanel.addView(tvInfo);

        btnStop = new Button(this);
        btnStop.setOnClickListener(v -> onStopClicked());
        runPanel.addView(btnStop);

        tvLog = text("", 13, FG, false);
        tvLog.setTypeface(Typeface.MONOSPACE);
        runPanel.addView(tvLog);
        tvMoves = text("", 12, DIM, false);
        tvMoves.setPadding(0, dp(8), 0, 0);
        runPanel.addView(tvMoves);

        setContentView(sv);
        refreshEngineButtons();
    }

    private void refreshEngineButtons() {
        btnA.setText("Движок A: " + displayName(engA));
        btnB.setText("Движок B: " + displayName(engB));
        btnBook.setText("Книга: " + (bookFile.isEmpty() ? "не выбрана" : new File(bookFile).getName()));
    }

    private void showBookPicker() {
        File dir = new File(Environment.getExternalStorageDirectory(), "DroidFish/book");
        File[] list = dir.listFiles();
        final List<File> files = new ArrayList<>();
        if (list != null) {
            for (File f : list) {
                String n = f.getName().toLowerCase(Locale.US);
                if (f.isFile() && (n.endsWith(".ctg") || n.endsWith(".bin") || n.endsWith(".abk")))
                    files.add(f);
            }
        }
        Collections.sort(files);
        List<String> labels = new ArrayList<>();
        labels.add("Без книги");
        for (File f : files)
            labels.add(f.getName());
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Дебютная книга (папка DroidFish/book)");
        b.setItems(labels.toArray(new String[0]), (d, which) -> {
            bookFile = which == 0 ? "" : files.get(which - 1).getAbsolutePath();
            refreshEngineButtons();
        });
        b.setNegativeButton("Отмена", null);
        b.show();
    }

    private static String displayName(String id) {
        if (id == null || id.isEmpty())
            return "выбрать…";
        if (MatchEngine.INTERNAL.equals(id))
            return "Stockfish (встроенный)";
        return shortName(id) + (isOex(id) ? " (из приложения)" : "");
    }

    private static boolean isOex(String id) {
        return EngineUtil.isOpenExchangeEngine(id);
    }

    private void showSettingsPanel() {
        settingsPanel.setVisibility(View.VISIBLE);
        runPanel.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void showRunPanel() {
        settingsPanel.setVisibility(View.GONE);
        runPanel.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        shownVersion = -1;
        startPolling();
    }

    // ------------------------------------------------------------------ engine picker

    private static final Set<String> HIDDEN_EXT = new HashSet<>(Arrays.asList(
            "ini", "txt", "md", "nnue", "cff", "cpp", "h", "c", "py", "sh", "yml", "yaml",
            "json", "o", "log", "pgn", "ctg", "bat", "gz", "zip", "png", "jpg"));
    private static final Set<String> HIDDEN_NAMES = new HashSet<>(Arrays.asList(
            "authors", "copying", "readme", "license", "makefile"));

    private void showPicker(final boolean forA, final String sub) {
        File base = new File(Environment.getExternalStorageDirectory(), "DroidFish/uci");
        File dir = sub.isEmpty() ? base : new File(base, sub);
        final List<String> labels = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        if (sub.isEmpty()) {
            labels.add("Stockfish (встроенный)");
            ids.add(MatchEngine.INTERNAL);
            try {
                List<ChessEngine> oex = new ChessEngineResolver(this).resolveEngines();
                List<String[]> found = new ArrayList<>();
                for (ChessEngine e : oex) {
                    if (e.getName() != null && e.getFileName() != null && e.getPackageName() != null) {
                        String path = new File(new File(base, EngineUtil.openExchangeDir),
                                EngineUtil.openExchangeFileName(e)).getAbsolutePath();
                        found.add(new String[]{e.getName() + " (из приложения)", path});
                    }
                }
                Collections.sort(found, (x, y) -> x[0].compareTo(y[0]));
                for (String[] f : found) {
                    labels.add(f[0]);
                    ids.add(f[1]);
                }
            } catch (RuntimeException ignore) {
            }
        } else {
            labels.add("⬆ .. (" + sub + ")");
            ids.add("\u0000up");
        }
        File[] list = dir.listFiles();
        List<File> dirs = new ArrayList<>(), files = new ArrayList<>();
        if (list != null) {
            for (File f : list) {
                String n = f.getName();
                if (n.startsWith("."))
                    continue;
                if (f.isDirectory()) {
                    if (sub.isEmpty() && (n.equals("logs") || n.equals("oex")))
                        continue;
                    dirs.add(f);
                } else {
                    String lower = n.toLowerCase(Locale.US);
                    int dot = lower.lastIndexOf('.');
                    String ext = dot >= 0 ? lower.substring(dot + 1) : "";
                    if (HIDDEN_EXT.contains(ext) || HIDDEN_NAMES.contains(lower))
                        continue;
                    files.add(f);
                }
            }
        }
        Collections.sort(dirs);
        Collections.sort(files);
        for (File d : dirs) {
            labels.add("\uD83D\uDCC1 " + d.getName());
            ids.add("\u0000dir:" + d.getName());
        }
        for (File f : files) {
            labels.add(f.getName());
            ids.add(f.getAbsolutePath());
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(forA ? "Движок A" : "Движок B");
        b.setItems(labels.toArray(new String[0]), (d, which) -> {
            String id = ids.get(which);
            if (id.equals("\u0000up")) {
                int slash = sub.lastIndexOf('/');
                showPicker(forA, slash < 0 ? "" : sub.substring(0, slash));
            } else if (id.startsWith("\u0000dir:")) {
                String name = id.substring(5);
                showPicker(forA, sub.isEmpty() ? name : sub + "/" + name);
            } else {
                if (forA)
                    engA = id;
                else
                    engB = id;
                refreshEngineButtons();
            }
        });
        b.setNegativeButton("Отмена", null);
        b.show();
    }

    // ------------------------------------------------------------------ start / stop

    private static int parseInt(EditText et, int def) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double parseDouble(EditText et, double def) {
        try {
            return Double.parseDouble(et.getText().toString().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String shortName(String id) {
        if (MatchEngine.INTERNAL.equals(id))
            return "Stockfish";
        String n = new File(id).getName();
        if (isOex(id)) {
            int dash = n.lastIndexOf('-');
            if (dash >= 0 && dash + 1 < n.length())
                n = n.substring(dash + 1);
        }
        return n;
    }

    private static String tag(int threads, int hash) {
        String t = "";
        if (threads > 0)
            t += " " + threads + "T";
        if (hash > 0)
            t += " " + hash + "MB";
        return t;
    }

    private void startMatch() {
        if (engA.isEmpty() || engB.isEmpty()) {
            new AlertDialog.Builder(this).setMessage("Выбери оба движка.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        MatchRunner.Config c = new MatchRunner.Config();
        c.engineA = engA;
        c.engineB = engB;
        c.threadsA = Math.max(0, parseInt(etThreadsA, 0));
        c.threadsB = Math.max(0, parseInt(etThreadsB, 0));
        c.hashA = Math.max(0, parseInt(etHashA, 0));
        c.hashB = Math.max(0, parseInt(etHashB, 0));
        double min = parseDouble(etMin, 1);
        double inc = parseDouble(etInc, 3);
        if (min <= 0 && inc <= 0)
            min = 1;
        c.baseMs = Math.max(1000, (long) (min * 60000));
        c.incMs = Math.max(0, (long) (inc * 1000));
        c.games = Math.max(1, parseInt(etGames, 10));
        c.overheadMs = Math.max(0, parseInt(etOverhead, 100));
        c.openings = cbOpenings.isChecked();
        c.bookFile = bookFile;
        c.bookA = cbBookA.isChecked();
        c.bookB = cbBookB.isChecked();
        c.bookMaxMoves = Math.max(1, parseInt(etBookMoves, 12));
        String na = shortName(engA) + tag(c.threadsA, c.hashA);
        String nb = shortName(engB) + tag(c.threadsB, c.hashB);
        if (na.equals(nb)) {
            na += " (A)";
            nb += " (B)";
        }
        c.nameA = na;
        c.nameB = nb;

        prefs.edit()
                .putString("engA", engA).putString("engB", engB)
                .putString("thrA", etThreadsA.getText().toString())
                .putString("thrB", etThreadsB.getText().toString())
                .putString("hashA", etHashA.getText().toString())
                .putString("hashB", etHashB.getText().toString())
                .putString("min", etMin.getText().toString())
                .putString("inc", etInc.getText().toString())
                .putString("games", etGames.getText().toString())
                .putString("ovh", etOverhead.getText().toString())
                .putBoolean("open", c.openings)
                .putString("book", bookFile)
                .putBoolean("bookA", c.bookA)
                .putBoolean("bookB", c.bookB)
                .putString("bookN", etBookMoves.getText().toString())
                .apply();

        runner = new MatchRunner(this, c);
        runner.start();
        btnStop.setEnabled(true);
        btnStop.setText("Остановить матч");
        showRunPanel();
    }

    private void onStopClicked() {
        MatchRunner r = runner;
        if (r == null) {
            showSettingsPanel();
            return;
        }
        if (r.isFinished()) {
            runner = null;
            polling = false;
            showSettingsPanel();
        } else {
            r.requestStop();
            btnStop.setEnabled(false);
            btnStop.setText("Останавливаю…");
        }
    }

    // ------------------------------------------------------------------ polling

    private void startPolling() {
        if (polling)
            return;
        polling = true;
        handler.post(pollTask);
    }

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling)
                return;
            MatchRunner r = runner;
            if (r != null)
                updateFrom(r.snapshot());
            handler.postDelayed(this, 120);
        }
    };

    private static String clockText(long ms) {
        if (ms < 0)
            ms = 0;
        long totalSec = ms / 1000;
        if (ms < 20000)
            return String.format(Locale.US, "%d.%d", totalSec, (ms % 1000) / 100);
        return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60);
    }

    private void updateFrom(MatchRunner.Snapshot s) {
        long now = SystemClock.elapsedRealtime();
        long wMs = s.whiteMs - (s.whiteRunning ? now - s.stamp : 0);
        long bMs = s.blackMs - (s.blackRunning ? now - s.stamp : 0);
        tvTop.setText("♚ " + s.blackName + "    " + clockText(bMs));
        tvBottom.setText("♔ " + s.whiteName + "    " + clockText(wMs));

        if (s.version != shownVersion) {
            shownVersion = s.version;
            board.setPosition(s.pos);
            if (s.lastMove != null)
                board.setSelection(s.lastMove.to);
            else
                board.setSelection(-1);
            tvStatus.setText(s.status + (s.gameNo > 0 && !s.opening.isEmpty() && !s.finished
                    ? "\nДебют: " + s.opening : "")
                    + (s.gameNo > 0 && !s.finished
                    ? String.format(Locale.US, "\nСчёт: %.1f : %.1f  (+%d =%d -%d)",
                            s.wins + s.draws * 0.5, s.losses + s.draws * 0.5, s.wins, s.draws, s.losses)
                    : ""));
            tvLog.setText(s.log);
            tvMoves.setText(s.moves);
            if (s.finished) {
                btnStop.setEnabled(true);
                btnStop.setText("Готово, назад к настройкам");
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (!s.pgnPath.isEmpty())
                    tvStatus.append("\nPGN: " + s.pgnPath);
            } else if (btnStop.isEnabled()) {
                btnStop.setText("Остановить матч");
            }
        }
        tvInfo.setText(s.finished ? "" : s.infoWhite + "\n" + s.infoBlack);
        if (!s.finished && btnStop.isEnabled())
            btnStop.setText("Остановить матч");
    }
}
