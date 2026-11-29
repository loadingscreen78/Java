package cellar.engine;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;
import cellar.formula.Evaluator;
import cellar.formula.Expr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A grid of cells and the machinery that keeps it consistent.
 *
 * <p>Writing a cell updates the dependency graph, collects everything downstream of it, splits that
 * set into strongly connected components, and evaluates the components in topological order. A
 * component that loops is marked {@code #CYCLE!} instead of being evaluated, and cells that read
 * it inherit the error. Only affected cells are touched, so the cost of an edit is proportional
 * to its reach, not to the size of the sheet.
 *
 * <p>All public methods are synchronized; the views they return are immutable.
 */
public final class Sheet {

    public static final int DEFAULT_COLS = 26;
    public static final int DEFAULT_ROWS = 100;
    public static final int MAX_RAW_LENGTH = 10_000;

    private static final int HISTORY_LIMIT = 500;
    private static final int CYCLE_PATH_LIMIT = 64;

    private final int cols;
    private final int rows;
    private final Map<CellAddress, Cell> cells = new HashMap<>();
    private final DependencyGraph graph = new DependencyGraph();
    private final History history = new History(HISTORY_LIMIT);
    private final Evaluator evaluator = new Evaluator(this::valueAt);
    private long version;

    public Sheet() {
        this(DEFAULT_COLS, DEFAULT_ROWS);
    }

    public Sheet(int cols, int rows) {
        if (cols < 1 || rows < 1) throw new IllegalArgumentException("A sheet needs at least one cell");
        this.cols = cols;
        this.rows = rows;
    }

    public int cols() {
        return cols;
    }

    public int rows() {
        return rows;
    }

    public boolean contains(CellAddress address) {
        return address.col() < cols && address.row() < rows;
    }

    // ---- writing ------------------------------------------------------------------------------

    /** Applies edits as one undoable action. */
    public synchronized Recalc apply(List<Edit> edits) {
        return applyEdits(edits, true);
    }

    public synchronized Recalc set(String ref, String raw) {
        return apply(List.of(Edit.of(ref, raw)));
    }

    public synchronized Recalc undo() {
        List<History.Change> changes = history.undo();
        if (changes == null) return nothing();
        return applyEdits(changes.stream().map(c -> new Edit(c.address(), c.before())).toList(), false);
    }

    public synchronized Recalc redo() {
        List<History.Change> changes = history.redo();
        if (changes == null) return nothing();
        return applyEdits(changes.stream().map(c -> new Edit(c.address(), c.after())).toList(), false);
    }

    /** Makes the sheet hold exactly these cells, as one undoable action. */
    public synchronized Recalc replaceAll(Map<CellAddress, String> raws) {
        List<Edit> edits = new ArrayList<>();
        for (CellAddress existing : cells.keySet()) {
            if (!raws.containsKey(existing)) edits.add(new Edit(existing, ""));
        }
        raws.forEach((address, raw) -> edits.add(new Edit(address, raw)));
        return apply(edits);
    }

    /** Replaces the contents without recording history, as when opening a file. */
    public synchronized void load(Map<CellAddress, String> raws) {
        cells.clear();
        graph.clear();
        history.clear();
        for (Map.Entry<CellAddress, String> entry : raws.entrySet()) {
            if (!contains(entry.getKey())) continue;
            String raw = normalize(entry.getValue());
            if (!raw.isEmpty()) write(entry.getKey(), raw);
        }
        version++;
        recalculate(new LinkedHashSet<>(cells.keySet()));
    }

    private Recalc applyEdits(List<Edit> edits, boolean record) {
        long started = System.nanoTime();
        Map<CellAddress, String> latest = new LinkedHashMap<>();
        for (Edit edit : edits) {
            if (!contains(edit.address())) {
                throw new IllegalArgumentException(edit.address() + " is outside the " + cols + "×" + rows + " sheet");
            }
            latest.put(edit.address(), normalize(edit.raw()));
        }

        List<History.Change> changes = new ArrayList<>();
        for (Map.Entry<CellAddress, String> entry : latest.entrySet()) {
            String before = rawAt(entry.getKey());
            if (before.equals(entry.getValue())) continue;
            changes.add(new History.Change(entry.getKey(), before, entry.getValue()));
            write(entry.getKey(), entry.getValue());
        }
        if (changes.isEmpty()) return nothing();

        if (record) history.record(changes);
        version++;
        Set<CellAddress> roots = changes.stream()
                .map(History.Change::address)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<CellView> updated = recalculate(roots);
        return new Recalc(version, updated, System.nanoTime() - started, history.canUndo(), history.canRedo());
    }

    private void write(CellAddress address, String raw) {
        if (raw.isEmpty()) {
            cells.remove(address);
            graph.setPrecedents(address, Set.of());
            return;
        }
        Cell cell = Cell.of(address, raw, this::contains);
        cells.put(address, cell);
        graph.setPrecedents(address, cell.precedents);
    }

    private static String normalize(String raw) {
        if (raw == null || raw.isBlank()) return "";
        if (raw.length() > MAX_RAW_LENGTH) {
            throw new IllegalArgumentException("A cell can hold at most " + MAX_RAW_LENGTH + " characters");
        }
        return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }

    // ---- recalculation ------------------------------------------------------------------------

    private List<CellView> recalculate(Set<CellAddress> roots) {
        Set<CellAddress> affected = graph.downstream(roots);
        List<List<CellAddress>> components = Tarjan.components(affected, graph::dependentsOf);
        Collections.reverse(components); // precedents first

        Map<CellAddress, Integer> depth = new HashMap<>();
        List<CellView> updated = new ArrayList<>();

        for (List<CellAddress> component : components) {
            Set<CellAddress> members = component.size() == 1 ? Set.of(component.getFirst()) : new HashSet<>(component);
            boolean cyclic = component.size() > 1 || graph.precedentsOf(component.getFirst()).contains(component.getFirst());

            int level = 0;
            for (CellAddress member : component) {
                for (CellAddress p : graph.precedentsOf(member)) {
                    Integer d = members.contains(p) ? null : depth.get(p);
                    if (d != null) level = Math.max(level, d + 1);
                }
            }

            for (CellAddress member : component) {
                depth.put(member, level);
                Cell cell = cells.get(member);
                if (cell == null) {
                    if (roots.contains(member)) updated.add(CellView.cleared(member, level));
                    continue;
                }
                cell.value = cyclic ? cycleError(member, members) : evaluate(cell);
                updated.add(view(cell, level));
            }
        }
        updated.sort(Comparator.comparingInt(CellView::depth).thenComparing(CellView::address));
        return updated;
    }

    private Value evaluate(Cell cell) {
        if (cell.formula == null) return cell.fixed;
        Value result = evaluator.evaluate(cell.formula);
        return result instanceof Value.Empty ? new Value.Num(0) : result;
    }

    private Value valueAt(CellAddress address) {
        Cell cell = cells.get(address);
        return cell == null ? Value.EMPTY : cell.value;
    }

    /** Finds the shortest loop back to {@code start}, so the message names an actual cycle. */
    private Value.Err cycleError(CellAddress start, Set<CellAddress> members) {
        if (members.size() > CYCLE_PATH_LIMIT) {
            return new Value.Err(ErrorCode.CYCLE, "Circular reference through " + members.size() + " cells");
        }
        Map<CellAddress, CellAddress> cameFrom = new HashMap<>();
        cameFrom.put(start, start);
        Deque<CellAddress> queue = new ArrayDeque<>(List.of(start));
        CellAddress closing = null;
        search:
        while (!queue.isEmpty()) {
            CellAddress current = queue.poll();
            for (CellAddress next : graph.precedentsOf(current).stream().sorted().toList()) {
                if (!members.contains(next)) continue;
                if (next.equals(start)) {
                    closing = current;
                    break search;
                }
                if (cameFrom.putIfAbsent(next, current) == null) queue.add(next);
            }
        }
        LinkedList<CellAddress> path = new LinkedList<>();
        if (closing != null) {
            for (CellAddress c = closing; !c.equals(start); c = cameFrom.get(c)) path.addFirst(c);
        }
        path.addFirst(start);
        path.addLast(start);
        String loop = path.stream().map(CellAddress::toString).collect(Collectors.joining(" → "));
        return new Value.Err(ErrorCode.CYCLE, "Circular reference: " + loop);
    }

    private Recalc nothing() {
        return new Recalc(version, List.of(), 0, history.canUndo(), history.canRedo());
    }

    // ---- reading ------------------------------------------------------------------------------

    public synchronized Snapshot snapshot() {
        List<CellView> views = cells.values().stream()
                .sorted(Comparator.comparing(c -> c.address))
                .map(c -> view(c, 0))
                .toList();
        return new Snapshot(cols, rows, version, views, history.canUndo(), history.canRedo());
    }

    /** Raw contents in reading order, which is what gets saved to disk. */
    public synchronized Map<CellAddress, String> raws() {
        Map<CellAddress, String> out = new TreeMap<>();
        cells.forEach((address, cell) -> out.put(address, cell.raw));
        return out;
    }

    public synchronized Value value(String ref) {
        return valueAt(CellAddress.parse(ref));
    }

    public synchronized String rawAt(CellAddress address) {
        Cell cell = cells.get(address);
        return cell == null ? "" : cell.raw;
    }

    public synchronized long version() {
        return version;
    }

    private static CellView view(Cell cell, int depth) {
        List<String> refs = cell.references.stream().map(Expr::toString).distinct().toList();
        return new CellView(cell.address, cell.raw, cell.value, refs, depth);
    }
}
