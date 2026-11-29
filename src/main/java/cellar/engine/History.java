package cellar.engine;

import cellar.core.CellAddress;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/** Undo and redo. One entry is one user action, however many cells it touched. */
final class History {

    record Change(CellAddress address, String before, String after) {}

    private final Deque<List<Change>> undo = new ArrayDeque<>();
    private final Deque<List<Change>> redo = new ArrayDeque<>();
    private final int limit;

    History(int limit) {
        this.limit = limit;
    }

    void record(List<Change> changes) {
        undo.push(List.copyOf(changes));
        while (undo.size() > limit) undo.removeLast();
        redo.clear();
    }

    /** Pops the latest action and parks it on the redo stack. Null when there is nothing to undo. */
    List<Change> undo() {
        List<Change> changes = undo.poll();
        if (changes != null) redo.push(changes);
        return changes;
    }

    List<Change> redo() {
        List<Change> changes = redo.poll();
        if (changes != null) undo.push(changes);
        return changes;
    }

    boolean canUndo() {
        return !undo.isEmpty();
    }

    boolean canRedo() {
        return !redo.isEmpty();
    }

    void clear() {
        undo.clear();
        redo.clear();
    }
}
