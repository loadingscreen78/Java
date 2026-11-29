package cellar.engine;

import cellar.core.CellAddress;

/** "Put this text in that cell." An empty string clears the cell. */
public record Edit(CellAddress address, String raw) {

    public static Edit of(String ref, String raw) {
        return new Edit(CellAddress.parse(ref), raw);
    }
}
