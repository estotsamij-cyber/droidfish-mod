package org.petero.droidfish.match;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.petero.droidfish.engine.EngineUtil;

import com.kalab.chess.enginesupport.ChessEngine;
import com.kalab.chess.enginesupport.ChessEngineResolver;

import android.content.Context;
import android.os.Environment;

/**
 * One UCI engine process used in an engine-vs-engine match.
 * Independent of the engine classes used for normal play, so two engines
 * (even two copies of the same engine) can run at the same time.
 */
public final class MatchEngine {
    /** Id used for the Stockfish that is bundled inside the app. */
    public static final String INTERNAL = "stockfish";

    private static final String EOF = "\u0000EOF";

    private final Context ctx;
    private final String id;
    private final String slot;

    private Process proc;
    private final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private volatile boolean alive = false;
    /** lower case option name -> real option name */
    private final Map<String, String> options = new HashMap<>();

    // Last search info, for display.
    public volatile int lastDepth = 0;
    public volatile String lastScore = "";
    /** True if the last search was played by White (score in lastScore is from that side). */
    public volatile boolean searchWhite = true;

    /** Last score from White's point of view (+ = White better). */
    public String lastScoreWhite() {
        String sc = lastScore;
        if (sc.isEmpty() || searchWhite)
            return sc;
        char c = sc.charAt(0);
        if (c == '+')
            return "-" + sc.substring(1);
        if (c == '-')
            return "+" + sc.substring(1);
        return sc;
    }
    public volatile long lastNps = 0;
    public volatile long lastNodes = 0;

    private final StringBuilder tail = new StringBuilder();

    private void addTail(String t) {
        synchronized (tail) {
            tail.append(t).append('\n');
            if (tail.length() > 1500)
                tail.delete(0, tail.length() - 1500);
        }
    }

    /** Last error output / info strings from the engine, for diagnostics. */
    public String errorTail() {
        synchronized (tail) {
            String t = tail.toString().trim();
            return t.length() > 400 ? t.substring(t.length() - 400) : t;
        }
    }

    private File internalEvalFile = null;
    private File internalEvalFileSmall = null;

    public MatchEngine(Context ctx, String id, String slot) {
        this.ctx = ctx.getApplicationContext();
        this.id = id;
        this.slot = slot;
    }

    public boolean isAlive() {
        return alive;
    }

    private File matchDir() {
        File d = new File(ctx.getFilesDir(), "match");
        d.mkdirs();
        return d;
    }

    /** Start the process. Returns null if ok, otherwise an error message. */
    public String start() {
        try {
            File exe = new File(matchDir(), "engine_" + slot + ".exe");
            if (INTERNAL.equals(id))
                prepareInternal(exe);
            else if (EngineUtil.isOpenExchangeEngine(id))
                exe = prepareOex(new File(id).getName());
            else
                copyExternal(new File(id), exe);
            if (!EngineUtil.chmod(exe.getAbsolutePath()))
                return "chmod failed";

            ProcessBuilder pb = new ProcessBuilder(exe.getAbsolutePath());
            File work = new File(Environment.getExternalStorageDirectory(), "DroidFish/uci/logs");
            if (work.isDirectory() && work.canRead())
                pb.directory(work);
            synchronized (EngineUtil.nativeLock) {
                proc = pb.start();
            }
            alive = true;
            lines.clear();
            final Process p = proc;
            Thread outThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(p.getInputStream()), 8192)) {
                    String s;
                    while ((s = br.readLine()) != null)
                        lines.add(s);
                } catch (IOException ignore) {
                }
                alive = false;
                lines.add(EOF);
            });
            outThread.setDaemon(true);
            outThread.start();
            Thread errThread = new Thread(() -> {
                try (BufferedReader er = new BufferedReader(
                        new InputStreamReader(p.getErrorStream()), 4096)) {
                    String s;
                    while ((s = er.readLine()) != null)
                        addTail("stderr: " + s);
                } catch (IOException ignore) {
                }
            });
            errThread.setDaemon(true);
            errThread.start();
            return null;
        } catch (IOException | SecurityException e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    private static void copyFile(InputStream is, File to) throws IOException {
        to.delete(); // avoids "text file busy" if an old copy is still running
        try (OutputStream os = new FileOutputStream(to)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0)
                os.write(buf, 0, n);
        } finally {
            is.close();
        }
    }

    /** Copy an Open Exchange engine (an engine provided by another app) to a private directory. */
    private File prepareOex(String openExchangeFileName) throws IOException {
        File dir = new File(matchDir(), "oex_" + slot);
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null)
            for (File f : old)
                f.delete();
        ChessEngineResolver resolver = new ChessEngineResolver(ctx);
        for (ChessEngine e : resolver.resolveEngines()) {
            if (e.getName() == null || e.getFileName() == null || e.getPackageName() == null)
                continue;
            if (EngineUtil.openExchangeFileName(e).equals(openExchangeFileName))
                return e.copyToFiles(ctx.getContentResolver(), dir);
        }
        throw new IOException("Движок из другого приложения не найден: " + openExchangeFileName);
    }

    private void copyExternal(File from, File to) throws IOException {
        if (to.exists() && to.length() == from.length() && to.lastModified() == from.lastModified())
            return;
        copyFile(new FileInputStream(from), to);
        to.setLastModified(from.lastModified());
    }

    private void prepareInternal(File exe) throws IOException {
        copyFile(ctx.getAssets().open(EngineUtil.internalStockFishName()), exe);
        File dir = matchDir();
        String[] assets = ctx.getAssets().list("");
        File big = null, small = null;
        long bigSize = -1, smallSize = Long.MAX_VALUE;
        if (assets != null) {
            for (String a : assets) {
                if (!a.endsWith(".nnue"))
                    continue;
                File f = new File(dir, a);
                if (!f.exists()) {
                    File tmp = new File(dir, a + ".tmp");
                    copyFile(ctx.getAssets().open(a), tmp);
                    if (!tmp.renameTo(f))
                        throw new IOException("rename failed");
                }
                if (f.length() > bigSize) {
                    bigSize = f.length();
                    big = f;
                }
                if (f.length() < smallSize) {
                    smallSize = f.length();
                    small = f;
                }
            }
        }
        internalEvalFile = big;
        internalEvalFileSmall = (small != big) ? small : null;
    }

    /** Send "uci" and read the option list. */
    public boolean uciInit(int timeoutMs) {
        options.clear();
        write("uci");
        long end = System.nanoTime() + timeoutMs * 1000000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1000000L;
            if (left <= 0)
                return false;
            String s = poll(left);
            if (s == null || s.equals(EOF))
                return false;
            if (s.equals("uciok"))
                break;
            if (s.startsWith("option name ")) {
                String rest = s.substring("option name ".length());
                int t = rest.indexOf(" type ");
                String name = t >= 0 ? rest.substring(0, t) : rest;
                options.put(name.trim().toLowerCase(Locale.US), name.trim());
            }
        }
        return true;
    }

    public boolean hasOption(String name) {
        return options.containsKey(name.toLowerCase(Locale.US));
    }

    /** Set a UCI option if the engine has it. */
    public void setOption(String name, String value) {
        String real = options.get(name.toLowerCase(Locale.US));
        if (real == null)
            return;
        if (value.isEmpty())
            value = "<empty>";
        write("setoption name " + real + " value " + value);
    }

    /** Apply the engine settings saved by DroidFish (the .ini file). */
    public void applyIni() {
        File ini;
        if (INTERNAL.equals(id))
            ini = new File(Environment.getExternalStorageDirectory(), "DroidFish/uci/stockfish.ini");
        else
            ini = new File(id + ".ini");
        Properties p = new Properties();
        try (FileInputStream is = new FileInputStream(ini)) {
            p.load(is);
        } catch (IOException | IllegalArgumentException ignore) {
        }
        for (Map.Entry<Object, Object> e : p.entrySet()) {
            if (!(e.getKey() instanceof String) || !(e.getValue() instanceof String))
                continue;
            String key = (String) e.getKey();
            String lk = key.toLowerCase(Locale.US);
            if (lk.equals("hash") || lk.equals("ponder") || lk.equals("multipv") ||
                lk.equals("syzygypath") || lk.equals("gaviotatbpath") ||
                lk.equals("uci_analysemode") || lk.equals("uci_chess960"))
                continue;
            if (INTERNAL.equals(id) && (lk.equals("evalfile") || lk.equals("evalfilesmall")))
                continue; // handled below
            setOption(key, (String) e.getValue());
        }
        if (INTERNAL.equals(id)) {
            if (internalEvalFile != null)
                setOption("EvalFile", internalEvalFile.getAbsolutePath());
            if (internalEvalFileSmall != null)
                setOption("EvalFileSmall", internalEvalFileSmall.getAbsolutePath());
        }
        // Tablebases as configured in DroidFish are not used in matches.
    }

    /** Wait until the engine answers "isready". */
    public boolean ready(int timeoutMs) {
        write("isready");
        long end = System.nanoTime() + timeoutMs * 1000000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1000000L;
            if (left <= 0)
                return false;
            String s = poll(left);
            if (s == null || s.equals(EOF))
                return false;
            if (s.equals("readyok"))
                return true;
        }
    }

    public boolean newGame() {
        write("ucinewgame");
        return ready(20000);
    }

    public static final String DEAD = "\u0000dead";

    /**
     * Run one search.
     * @return best move in UCI notation, null if no answer within timeoutMs,
     *         or DEAD if the engine process died.
     */
    public String search(String positionCmd, String goCmd, long timeoutMs) {
        lines.clear();
        lastDepth = 0;
        lastScore = "";
        lastNps = 0;
        lastNodes = 0;
        write(positionCmd);
        write(goCmd);
        long end = System.nanoTime() + timeoutMs * 1000000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1000000L;
            if (left <= 0)
                return null;
            String s = poll(left);
            if (s == null)
                return null;
            if (s.equals(EOF))
                return DEAD;
            if (s.startsWith("info string"))
                addTail(s);
            else if (s.startsWith("info "))
                parseInfo(s);
            else if (s.startsWith("bestmove")) {
                String[] t = s.split("\\s+");
                return t.length > 1 ? t[1] : "";
            }
        }
    }

    /** Ask the engine to stop and swallow its answer. */
    public void stopAndDrain() {
        write("stop");
        long end = System.nanoTime() + 1500 * 1000000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1000000L;
            if (left <= 0)
                return;
            String s = poll(left);
            if (s == null || s.equals(EOF) || s.startsWith("bestmove"))
                return;
        }
    }

    public void write(String line) {
        Process p = proc;
        if (p == null)
            return;
        try {
            OutputStream os = p.getOutputStream();
            os.write((line + "\n").getBytes());
            os.flush();
        } catch (IOException ignore) {
        }
    }

    private String poll(long ms) {
        try {
            return lines.poll(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private void parseInfo(String s) {
        if (s.startsWith("info string"))
            return;
        String[] t = s.split("\\s+");
        boolean hasScore = false;
        String score = null;
        for (int i = 1; i < t.length; i++) {
            try {
                switch (t[i]) {
                case "depth":
                    lastDepth = Integer.parseInt(t[++i]);
                    break;
                case "nodes":
                    lastNodes = Long.parseLong(t[++i]);
                    break;
                case "nps":
                    lastNps = Long.parseLong(t[++i]);
                    break;
                case "score":
                    if (t[i + 1].equals("cp")) {
                        score = String.format(Locale.US, "%+.2f", Integer.parseInt(t[i + 2]) / 100.0);
                        hasScore = true;
                    } else if (t[i + 1].equals("mate")) {
                        int m = Integer.parseInt(t[i + 2]);
                        score = (m > 0 ? "+M" : "-M") + Math.abs(m);
                        hasScore = true;
                    }
                    i += 2;
                    break;
                case "pv":
                    i = t.length; // rest is the variation
                    break;
                default:
                    break;
                }
            } catch (RuntimeException ignore) {
                // malformed info line, ignore
            }
        }
        if (hasScore && !s.contains("lowerbound") && !s.contains("upperbound"))
            lastScore = score;
    }

    /** Shut the process down. */
    public void quit() {
        Process p = proc;
        if (p == null)
            return;
        write("quit");
        for (int i = 0; i < 20; i++) {
            try {
                p.exitValue();
                break;
            } catch (IllegalThreadStateException e) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        p.destroy();
        proc = null;
        alive = false;
    }
}
