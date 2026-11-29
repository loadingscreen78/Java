package cellar.engine;

import java.util.List;

/**
 * The outcome of one edit: every cell that was recalculated, in wave order.
 *
 * @param nanos wall time spent applying the edit and recalculating
 */
public record Recalc(long version, List<CellView> cells, long nanos, boolean canUndo, boolean canRedo) {

    public boolean isEmpty() {
        return cells.isEmpty();
    }

    public int levels() {
        return cells.stream().mapToInt(CellView::depth).max().orElse(-1) + 1;
    }
}
