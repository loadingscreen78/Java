package cellar.engine;

import cellar.core.CellAddress;
import cellar.core.Value;

import java.util.List;

/**
 * An immutable picture of one cell, safe to hand outside the sheet's lock.
 *
 * @param refs  the references the formula is written with, such as {@code B2} or {@code C2:C6}
 * @param depth how many steps from the edited cell this one sits in the recalculation wave
 */
public record CellView(CellAddress address, String raw, Value value, List<String> refs, int depth) {

    static CellView cleared(CellAddress address, int depth) {
        return new CellView(address, "", Value.EMPTY, List.of(), depth);
    }
}
