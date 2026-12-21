package org.petero.droidfish.match;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.petero.droidfish.book.EcoDb;
import org.petero.droidfish.book.MatchBook;
import org.petero.droidfish.gamelogic.ChessParseError;
import org.petero.droidfish.gamelogic.GameTree;
import org.petero.droidfish.gamelogic.Move;
import org.petero.droidfish.gamelogic.MoveGen;
import org.petero.droidfish.gamelogic.Piece;
import org.petero.droidfish.gamelogic.Position;
import org.petero.droidfish.gamelogic.TextIO;
import org.petero.droidfish.gamelogic.UndoInfo;

import android.content.Context;
import android.os.Environment;
import android.os.SystemClock;

/** Plays a series of games between two UCI engines. */
public final class MatchRunner implements Runnable {

    public static final class Config {
        public String engineA = "", engineB = "";   // path or MatchEngine.INTERNAL
        public String nameA = "A", nameB = "B";
        public long baseMs = 60000, incMs = 0;
        public int games = 10;
        public int threadsA = 0, threadsB = 0;      // 0 = as saved in DroidFish
        public int hashA = 0, hashB = 0;            // 0 = default (128 MB)
        public int overheadMs = 100;
        public boolean openings = true;
        public String bookFile = "";            // .ctg / .bin / .abk, empty = none
        public boolean bookA = false, bookB = false;
        public int bookMaxMoves = 12;           // book is used for at most this many moves per side
    }

    /** Immutable copy of the state, for the GUI. */
    public static final class Snapshot {
        public Position pos = new Position();
        public Move lastMove = null;
        public String whiteName = "", blackName = "";
        public long whiteMs, blackMs;
        public boolean whiteRunning, blackRunning;
        public long stamp;               // SystemClock.elapsedRealtime() when the clocks were valid
        public int gameNo, games;
        public double score;             // from the point of view of engine A
        public int wins, draws, losses;
        public String status = "";
        public String log = "";
        public String infoWhite = "", infoBlack = "";
        public String opening = "";
        public String moves = "";
        public boolean finished;
        public String pgnPath = "";
        public String summary = "";
        public long version;
    }

    private final Context ctx;
    private final Config cfg;
    private volatile boolean stopRequested = false;
    private volatile boolean finished = false;
    private Thread thread;

    private MatchEngine engA, engB;
    private volatile MatchEngine active;

    // State shared with the GUI, guarded by "this".
    private Position curPos = new Position();
    private Move curLastMove = null;
    private String whiteName = "", blackName = "";
    private long whiteMs, blackMs;
    private boolean whiteRunning, blackRunning;
    private long stamp = 0;
    private int gameNo = 0;
    private int wins = 0, draws = 0, losses = 0;
    private String status = "Запуск...";
    private final StringBuilder log = new StringBuilder();
    private String movesText = "";
    private String openingName = "";
    private String pgnPath = "";
    private boolean aIsWhiteNow = true;
    private String summary = "";
    private long version = 0;

    private File pgnFile = null;
    private MatchBook book = null;

    public MatchRunner(Context ctx, Config cfg) {
        this.ctx = ctx.getApplicationContext();
        this.cfg = cfg;
    }

    public void start() {
        thread = new Thread(this, "engine-match");
        thread.start();
    }

    public boolean isFinished() {
        return finished;
    }

    public void requestStop() {
        stopRequested = true;
        MatchEngine e = active;
        if (e != null)
            e.write("stop");
    }

    public synchronized Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.pos = new Position(curPos);
        s.lastMove = curLastMove;
        s.whiteName = whiteName;
        s.blackName = blackName;
        s.whiteMs = whiteMs;
        s.blackMs = blackMs;
        s.whiteRunning = whiteRunning;
        s.blackRunning = blackRunning;
        s.stamp = stamp;
        s.gameNo = gameNo;
        s.games = cfg.games;
        s.wins = wins;
        s.draws = draws;
        s.losses = losses;
        s.score = wins + draws * 0.5;
        s.status = status;
        s.log = log.toString();
        s.moves = movesText;
        s.opening = openingName;
        s.finished = finished;
        s.pgnPath = pgnPath;
        s.summary = summary;
        s.version = version;
        MatchEngine a = engA, b = engB;
        String ia = engineInfo(a), ib = engineInfo(b);
        if (aIsWhiteNow) {
            s.infoWhite = cfg.nameA + ": " + ia;
            s.infoBlack = cfg.nameB + ": " + ib;
        } else {
            s.infoWhite = cfg.nameB + ": " + ib;
            s.infoBlack = cfg.nameA + ": " + ia;
        }
        return s;
    }

    private static String engineInfo(MatchEngine e) {
        if (e == null || e.lastDepth == 0)
            return "-";
        String speed;
        long nps = e.lastNps;
        if (nps >= 1000000)
            speed = String.format(Locale.US, "%.1f MN/s", nps / 1e6);
        else if (nps >= 1000)
            speed = String.format(Locale.US, "%.0f kN/s", nps / 1e3);
        else
            speed = String.format(Locale.US, "%d N/s", nps);
        String sw = e.lastScoreWhite();
        return String.format(Locale.US, "%s  d%d  %s", sw.isEmpty() ? "?" : sw,
                             e.lastDepth, speed);
    }

    // ------------------------------------------------------------------

    @Override
    public void run() {
        try {
            setStatus("Запускаю движки...");
            engA = startEngine("a", cfg.engineA, cfg.threadsA, cfg.hashA);
            engB = startEngine("b", cfg.engineB, cfg.threadsB, cfg.hashB);

            if (!cfg.bookFile.isEmpty() && (cfg.bookA || cfg.bookB)) {
                book = MatchBook.open(cfg.bookFile);
                if (book == null)
                    addLog("Не удалось открыть книгу, играем без неё: " + cfg.bookFile);
            }

            List<String[]> lines = new ArrayList<>();
            for (String line : Openings.LINES)
                lines.add(line.split(" "));
            Collections.shuffle(lines, new Random(System.nanoTime()));

            for (int g = 0; g < cfg.games && !stopRequested; g++) {
                String[] opening = cfg.openings ? lines.get((g / 2) % lines.size()) : new String[0];
                playGame(g, opening);
            }
        } catch (Throwable t) {
            String m = t.getMessage();
            addLog("Ошибка: " + (m == null ? t.toString() : m));
            setStatus("Ошибка: " + (m == null ? t.toString() : m));
        } finally {
            active = null;
            try {
                if (engA != null)
                    engA.quit();
                if (engB != null)
                    engB.quit();
            } catch (Throwable ignore) {
            }
            finishUp();
        }
    }

    private void finishUp() {
        synchronized (this) {
            int n = wins + draws + losses;
            StringBuilder sb = new StringBuilder();
            sb.append(stopRequested ? "Остановлено. " : "Матч окончен. ");
            sb.append(String.format(Locale.US, "%s %.1f : %.1f %s  (+%d =%d -%d)",
                                    cfg.nameA, wins + draws * 0.5, losses + draws * 0.5, cfg.nameB,
                                    wins, draws, losses));
            if (n > 0)
                sb.append("\n").append(eloText(wins, draws, losses));
            summary = sb.toString();
            status = summary;
            whiteRunning = blackRunning = false;
            finished = true;
            version++;
        }
    }

    private MatchEngine startEngine(String slot, String id, int threads, int hash) throws IOException {
        setStatus("Запускаю движок " + slot.toUpperCase(Locale.US) + "...");
        MatchEngine e = new MatchEngine(ctx, id, slot);
        String err = e.start();
        if (err != null)
            throw new IOException("Движок " + slot.toUpperCase(Locale.US) + " не запустился: " + err);
        if (!e.uciInit(20000)) {
            e.quit();
            throw new IOException("Движок " + slot.toUpperCase(Locale.US) + " не ответил на uci");
        }
        e.applyIni();
        if (threads > 0)
            e.setOption("Threads", Integer.toString(threads));
        e.setOption("Hash", Integer.toString(hash > 0 ? hash : 128));
        e.setOption("Move Overhead", Integer.toString(cfg.overheadMs));
        e.setOption("Ponder", "false");
        e.setOption("MultiPV", "1");
        if (!e.ready(60000)) {
            e.quit();
            throw new IOException("Движок " + slot.toUpperCase(Locale.US) + " не готов");
        }
        return e;
    }

    private static final int MAX_PLIES = 600;

    private void playGame(int g, String[] opening) throws IOException {
        // Restart a crashed engine if needed.
        if (!engA.isAlive()) {
            engA.quit();
            engA = startEngine("a", cfg.engineA, cfg.threadsA, cfg.hashA);
        }
        if (!engB.isAlive()) {
            engB.quit();
            engB = startEngine("b", cfg.engineB, cfg.threadsB, cfg.hashB);
        }

        final boolean aWhite = (g % 2 == 0);
        final MatchEngine white = aWhite ? engA : engB;
        final MatchEngine black = aWhite ? engB : engA;
        final String wName = aWhite ? cfg.nameA : cfg.nameB;
        final String bName = aWhite ? cfg.nameB : cfg.nameA;

        if (!engA.newGame() || !engB.newGame())
            throw new IOException("Движок не отвечает перед партией");

        Position pos;
        try {
            pos = TextIO.readFEN(TextIO.startPosFEN);
        } catch (ChessParseError e) {
            throw new IOException("FEN");
        }
        final Position startPos = new Position(pos);
        List<Move> moveObjs = new ArrayList<>();
        List<String> uci = new ArrayList<>();
        List<String> san = new ArrayList<>();
        List<String> comments = new ArrayList<>();
        List<Long> hashes = new ArrayList<>();
        hashes.add(pos.zobristHash());

        synchronized (this) {
            gameNo = g + 1;
            aIsWhiteNow = aWhite;
            whiteName = wName;
            blackName = bName;
            curPos = new Position(pos);
            curLastMove = null;
            whiteMs = blackMs = cfg.baseMs;
            whiteRunning = blackRunning = false;
            movesText = "";
            openingName = "";
            status = "Партия " + (g + 1) + " из " + cfg.games;
            stamp = SystemClock.elapsedRealtime();
            version++;
        }

        // Opening moves.
        for (String u : opening) {
            Move m = findLegal(pos, u);
            if (m == null)
                break;
            ArrayList<Move> legal = MoveGen.instance.legalMoves(pos);
            san.add(sanOf(pos, m, legal));
            comments.add("book");
            uci.add(u);
            moveObjs.add(m);
            pos.makeMove(m, new UndoInfo());
            hashes.add(pos.zobristHash());
            publishPos(pos, m, null, 0, 0);
        }
        updateMoves(san);
        updateOpening(uci);

        long wClock = cfg.baseMs, bClock = cfg.baseMs;
        String result = null;        // "1-0", "0-1", "1/2-1/2"
        String termination = null;   // short reason, for log and PGN

        while (result == null) {
            if (stopRequested)
                return; // game abandoned, not counted

            ArrayList<Move> legal = MoveGen.instance.legalMoves(pos);
            if (legal.isEmpty()) {
                if (MoveGen.inCheck(pos)) {
                    result = pos.whiteMove ? "0-1" : "1-0";
                    termination = "мат";
                } else {
                    result = "1/2-1/2";
                    termination = "пат";
                }
                break;
            }
            if (pos.halfMoveClock >= 100) {
                result = "1/2-1/2";
                termination = "правило 50 ходов";
                break;
            }
            if (countHash(hashes, pos.zobristHash()) >= 3) {
                result = "1/2-1/2";
                termination = "троекратное повторение";
                break;
            }
            if (insufficientMaterial(pos)) {
                result = "1/2-1/2";
                termination = "недостаточно материала";
                break;
            }
            if (uci.size() >= MAX_PLIES) {
                result = "1/2-1/2";
                termination = "слишком длинная партия";
                break;
            }

            final boolean whiteToMove = pos.whiteMove;
            final MatchEngine mover = whiteToMove ? white : black;
            final long myClock = whiteToMove ? wClock : bClock;

            StringBuilder posCmd = new StringBuilder("position startpos");
            if (!uci.isEmpty()) {
                posCmd.append(" moves");
                for (String u : uci)
                    posCmd.append(' ').append(u);
            }
            String goCmd = String.format(Locale.US, "go wtime %d btime %d winc %d binc %d",
                                         Math.max(1, wClock), Math.max(1, bClock), cfg.incMs, cfg.incMs);

            synchronized (this) {
                whiteRunning = whiteToMove;
                blackRunning = !whiteToMove;
                whiteMs = wClock;
                blackMs = bClock;
                stamp = SystemClock.elapsedRealtime();
                version++;
            }

            String best = null;
            long elapsed = 0;
            boolean fromBook = false;
            boolean moverIsA = (whiteToMove == aWhite);
            if (book != null && (moverIsA ? cfg.bookA : cfg.bookB)
                    && uci.size() < cfg.bookMaxMoves * 2) {
                Move bm = book.pick(startPos, moveObjs, pos);
                if (bm != null) {
                    best = TextIO.moveToUCIString(bm);
                    fromBook = true;
                }
            }
            if (!fromBook) {
                active = mover;
                mover.searchWhite = whiteToMove;
                long t0 = System.nanoTime();
                best = mover.search(posCmd.toString(), goCmd, myClock + 5000);
                elapsed = (System.nanoTime() - t0) / 1000000L;
                active = null;
            }

            if (stopRequested)
                return; // game abandoned, not counted

            String moverName = whiteToMove ? wName : bName;
            boolean moverIsWhite = whiteToMove;
            if (best == null || MatchEngine.DEAD.equals(best)) {
                String et = mover.errorTail();
                addLog("[" + (whiteToMove ? wName : bName) + "] "
                       + (best == null ? "нет ответа" : "процесс завершился")
                       + (et.isEmpty() ? "" : ":\n" + et));
            }
            if (best == null) {
                mover.stopAndDrain();
                result = moverIsWhite ? "0-1" : "1-0";
                termination = moverName + " просрочил время";
                break;
            }
            if (MatchEngine.DEAD.equals(best)) {
                result = moverIsWhite ? "0-1" : "1-0";
                termination = "движок " + moverName + " упал";
                break;
            }
            if (elapsed > myClock) {
                result = moverIsWhite ? "0-1" : "1-0";
                termination = moverName + " просрочил время";
                break;
            }
            Move m = findLegal(pos, best);
            if (m == null) {
                result = moverIsWhite ? "0-1" : "1-0";
                termination = moverName + " сделал неправильный ход (" + best + ")";
                break;
            }

            long newClock = myClock - elapsed + cfg.incMs;
            if (moverIsWhite)
                wClock = newClock;
            else
                bClock = newClock;

            if (fromBook) {
                comments.add("book");
            } else {
                String sw = mover.lastScoreWhite();
                String sc = sw.isEmpty() ? "?" : sw;
                comments.add(String.format(Locale.US, "%s/%d %.2fs", sc, mover.lastDepth, elapsed / 1000.0));
            }
            san.add(sanOf(pos, m, legal));
            uci.add(best);
            moveObjs.add(m);
            pos.makeMove(m, new UndoInfo());
            hashes.add(pos.zobristHash());
            publishPos(pos, m, moverIsWhite ? "w" : "b", wClock, bClock);
            updateMoves(san);
            updateOpening(uci);
        }

        // Game finished: record.
        boolean aWins = (result.equals("1-0") && aWhite) || (result.equals("0-1") && !aWhite);
        boolean bWins = (result.equals("1-0") && !aWhite) || (result.equals("0-1") && aWhite);
        synchronized (this) {
            if (aWins)
                wins++;
            else if (bWins)
                losses++;
            else
                draws++;
            whiteRunning = blackRunning = false;
            version++;
        }
        addLog(String.format(Locale.US, "%d. %s – %s   %s   (%s, %d ход.)",
                             g + 1, wName, bName, result, termination, (uci.size() + 1) / 2));
        setStatus(String.format(Locale.US, "Партия %d окончена: %s", g + 1, result));
        savePgn(g, wName, bName, result, termination, uci, san, comments);
    }

    private static int countHash(List<Long> hashes, long h) {
        int n = 0;
        for (Long x : hashes)
            if (x == h)
                n++;
        return n;
    }

    private static Move findLegal(Position pos, String uciMove) {
        Move m = TextIO.UCIstringToMove(uciMove);
        if (m == null)
            return null;
        for (Move l : MoveGen.instance.legalMoves(pos))
            if (l.equals(m))
                return l;
        return null;
    }

    private static String sanOf(Position pos, Move m, ArrayList<Move> legal) {
        String s = TextIO.moveToString(pos, m, false, false, legal);
        return s.replaceAll("([a-h][18])([QRBN])", "$1=$2");
    }

    private static boolean insufficientMaterial(Position pos) {
        int minors = 0;
        for (int sq = 0; sq < 64; sq++) {
            int p = pos.getPiece(sq);
            switch (p) {
            case Piece.WQUEEN: case Piece.BQUEEN:
            case Piece.WROOK: case Piece.BROOK:
            case Piece.WPAWN: case Piece.BPAWN:
                return false;
            case Piece.WBISHOP: case Piece.BBISHOP:
            case Piece.WKNIGHT: case Piece.BKNIGHT:
                minors++;
                break;
            default:
                break;
            }
        }
        return minors <= 1;
    }

    // ------------------------------------------------------------------

    private void publishPos(Position pos, Move last, String mover, long w, long b) {
        synchronized (this) {
            curPos = new Position(pos);
            curLastMove = last;
            if (mover != null) {
                whiteMs = w;
                blackMs = b;
            }
            whiteRunning = blackRunning = false;
            stamp = SystemClock.elapsedRealtime();
            version++;
        }
    }

    private synchronized void updateMoves(List<String> san) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < san.size(); i++) {
            if (i % 2 == 0)
                sb.append((i / 2) + 1).append(". ");
            sb.append(san.get(i)).append(' ');
        }
        movesText = sb.toString();
        version++;
    }

    /** Opening name (ECO database of DroidFish) for the moves played so far. */
    private void updateOpening(List<String> uci) {
        if (uci.size() > 40)
            return;
        String name = "";
        try {
            GameTree gt = new GameTree(null);
            for (String u : uci) {
                int idx = gt.addMove(u, "", 0, "", "");
                if (idx < 0)
                    break;
                gt.goForward(idx);
            }
            EcoDb.Result r = gt.getGameECO();
            if (!r.eco.isEmpty())
                name = r.getName();
        } catch (Throwable ignore) {
            // opening name is optional
        }
        synchronized (this) {
            if (!name.equals(openingName)) {
                openingName = name;
                version++;
            }
        }
    }

    private synchronized void setStatus(String s) {
        status = s;
        version++;
    }

    private synchronized void addLog(String s) {
        log.append(s).append('\n');
        version++;
    }

    private static String eloText(int w, int d, int l) {
        int n = w + d + l;
        double s = (w + 0.5 * d) / n;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "Результат A: %.1f%%", s * 100));
        if (s > 0 && s < 1) {
            double elo = eloFromScore(s);
            double var = (w * sq(1 - s) + d * sq(0.5 - s) + l * sq(s)) / n;
            double se = Math.sqrt(var / n);
            double lo = eloFromScore(clamp(s - 1.96 * se));
            double hi = eloFromScore(clamp(s + 1.96 * se));
            sb.append(String.format(Locale.US, ",  разница ≈ %+.0f Elo (±%.0f)", elo, (hi - lo) / 2));
            if (n < 40)
                sb.append("\nМало партий: цифра очень приблизительная.");
        }
        return sb.toString();
    }

    private static double sq(double x) {
        return x * x;
    }

    private static double clamp(double x) {
        return Math.min(0.9999, Math.max(0.0001, x));
    }

    private static double eloFromScore(double s) {
        return -400.0 * Math.log10(1.0 / s - 1.0);
    }

    // ------------------------------------------------------------------

    private void savePgn(int g, String wName, String bName, String result, String term,
                         List<String> uci, List<String> san, List<String> comments) {
        try {
            if (pgnFile == null) {
                File dir = new File(Environment.getExternalStorageDirectory(), "DroidFish/pgn");
                dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                pgnFile = new File(dir, "match_" + ts + ".pgn");
                synchronized (this) {
                    pgnPath = pgnFile.getAbsolutePath();
                }
            }
            StringBuilder sb = new StringBuilder();
            sb.append("[Event \"DroidFish Mod engine match\"]\n");
            sb.append("[Site \"?\"]\n");
            sb.append("[Date \"").append(new SimpleDateFormat("yyyy.MM.dd", Locale.US).format(new Date())).append("\"]\n");
            sb.append("[Round \"").append(g + 1).append("\"]\n");
            sb.append("[White \"").append(wName).append("\"]\n");
            sb.append("[Black \"").append(bName).append("\"]\n");
            sb.append("[Result \"").append(result).append("\"]\n");
            String on;
            synchronized (this) {
                on = openingName;
            }
            if (!on.isEmpty()) {
                int c = on.indexOf(':');
                if (c > 0)
                    sb.append("[ECO \"").append(on.substring(0, c)).append("\"]\n");
                sb.append("[Opening \"").append((c > 0 ? on.substring(c + 1).trim() : on).replace('"', '\'')).append("\"]\n");
            }
            sb.append(String.format(Locale.US, "[TimeControl \"%s+%s\"]\n",
                                    trimNum(cfg.baseMs / 1000.0), trimNum(cfg.incMs / 1000.0)));
            sb.append("[Termination \"").append(term.replace('"', '\'')).append("\"]\n\n");

            StringBuilder mt = new StringBuilder();
            for (int i = 0; i < san.size(); i++) {
                if (i % 2 == 0)
                    mt.append((i / 2) + 1).append(". ");
                mt.append(san.get(i)).append(" {").append(comments.get(i)).append("} ");
            }
            mt.append(result);
            // wrap lines
            int col = 0;
            for (String tok : mt.toString().split(" ")) {
                if (col + tok.length() + 1 > 80) {
                    sb.append('\n');
                    col = 0;
                } else if (col > 0) {
                    sb.append(' ');
                    col++;
                }
                sb.append(tok);
                col += tok.length();
            }
            sb.append("\n\n");
            try (FileOutputStream os = new FileOutputStream(pgnFile, true)) {
                os.write(sb.toString().getBytes("UTF-8"));
            }
        } catch (IOException e) {
            addLog("Не удалось сохранить PGN: " + e.getMessage());
        }
    }

    private static String trimNum(double d) {
        if (d == Math.floor(d))
            return String.format(Locale.US, "%d", (long) d);
        return String.format(Locale.US, "%.2f", d);
    }
}
