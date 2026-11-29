package cellar.engine;

import java.util.List;

/** The whole sheet at one version. */
public record Snapshot(int cols, int rows, long version, List<CellView> cells, boolean canUndo, boolean canRedo) {}
