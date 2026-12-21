package org.petero.droidfish.book;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.petero.droidfish.book.DroidBook.BookEntry;
import org.petero.droidfish.book.IOpeningBook.BookPosInput;
import org.petero.droidfish.gamelogic.Move;
import org.petero.droidfish.gamelogic.MoveGen;
import org.petero.droidfish.gamelogic.Position;

/**
 * Opening book access for engine matches. Unlike DroidBook this is not a
 * singleton, so it does not disturb the book settings of the main game.
 */
public final class MatchBook {
    private final IOpeningBook book;
    private final Random rnd = new Random(System.nanoTime());

    /** Return true if the file extension is a supported book format. */
    public static boolean supported(String filename) {
        BookOptions o = new BookOptions();
        o.filename = filename;
        return CtgBook.canHandle(o) || PolyglotBook.canHandle(o) || AbkBook.canHandle(o);
    }

    /** @return null if the file format is not supported. */
    public static MatchBook open(String filename) {
        BookOptions o = new BookOptions();
        o.filename = filename;
        IOpeningBook b;
        if (CtgBook.canHandle(o))
            b = new CtgBook();
        else if (PolyglotBook.canHandle(o))
            b = new PolyglotBook();
        else if (AbkBook.canHandle(o))
            b = new AbkBook();
        else
            return null;
        b.setOptions(o);
        if (!b.enabled())
            return null;
        return new MatchBook(b);
    }

    private MatchBook(IOpeningBook book) {
        this.book = book;
    }

    /**
     * Pick a random book move (weighted), or null if the position is not in the book.
     * @param startPos Position before the first move in "moves".
     * @param moves    Moves leading from startPos to currPos.
     * @param currPos  Current position.
     */
    public synchronized Move pick(Position startPos, List<Move> moves, Position currPos) {
        ArrayList<BookEntry> entries;
        try {
            entries = book.getBookEntries(new BookPosInput(currPos, startPos, new ArrayList<>(moves)));
        } catch (RuntimeException e) {
            return null;
        }
        if (entries == null || entries.isEmpty())
            return null;
        ArrayList<Move> legal = MoveGen.instance.legalMoves(currPos);
        double sum = 0;
        for (BookEntry be : entries) {
            if (!legal.contains(be.move))
                return null; // hash collision or corrupt book
            if (be.weight > 0)
                sum += be.weight;
        }
        if (sum <= 0)
            return null;
        double r = rnd.nextDouble() * sum;
        double acc = 0;
        for (BookEntry be : entries) {
            if (be.weight <= 0)
                continue;
            acc += be.weight;
            if (r < acc)
                return be.move;
        }
        return entries.get(entries.size() - 1).move;
    }
}
