package cellar.engine;

import cellar.core.CellAddress;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Who reads whom. Edges are kept in both directions so that "what does B7 read?" and
 * "what must be recalculated when B7 changes?" are both a single map lookup.
 */
final class DependencyGraph {

    private final Map<CellAddress, Set<CellAddress>> precedents = new HashMap<>();
    private final Map<CellAddress, Set<CellAddress>> dependents = new HashMap<>();

    void setPrecedents(CellAddress cell, Set<CellAddress> reads) {
        Set<CellAddress> old = precedents.remove(cell);
        if (old != null) {
            for (CellAddress p : old) {
                Set<CellAddress> readers = dependents.get(p);
                if (readers == null) continue;
                readers.remove(cell);
                if (readers.isEmpty()) dependents.remove(p);
            }
        }
        if (reads.isEmpty()) return;
        precedents.put(cell, new HashSet<>(reads));
        for (CellAddress p : reads) dependents.computeIfAbsent(p, k -> new HashSet<>()).add(cell);
    }

    Set<CellAddress> precedentsOf(CellAddress cell) {
        return precedents.getOrDefault(cell, Set.of());
    }

    Set<CellAddress> dependentsOf(CellAddress cell) {
        return dependents.getOrDefault(cell, Set.of());
    }

    /** The roots plus everything that transitively reads them. */
    Set<CellAddress> downstream(Collection<CellAddress> roots) {
        Set<CellAddress> seen = new LinkedHashSet<>(roots);
        Deque<CellAddress> queue = new ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            for (CellAddress next : dependentsOf(queue.poll())) {
                if (seen.add(next)) queue.add(next);
            }
        }
        return seen;
    }

    void clear() {
        precedents.clear();
        dependents.clear();
    }
}
