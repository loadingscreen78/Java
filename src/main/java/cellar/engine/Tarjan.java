package cellar.engine;

import cellar.core.CellAddress;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Tarjan's strongly connected components, written iteratively so that a ten-thousand-cell
 * chain cannot overflow the call stack.
 *
 * <p>Components come out in reverse topological order: a component is emitted only after every
 * component reachable from it. Reverse the list and precedents come before the cells that read them.
 * Any component with more than one cell, or a cell that reads itself, is a circular reference.
 */
final class Tarjan {

    private record Frame(CellAddress node, Iterator<CellAddress> edges) {}

    private Tarjan() {}

    static List<List<CellAddress>> components(Collection<CellAddress> nodes,
                                              Function<CellAddress, Set<CellAddress>> edges) {
        Map<CellAddress, Integer> index = new HashMap<>();
        Map<CellAddress, Integer> low = new HashMap<>();
        Deque<CellAddress> stack = new ArrayDeque<>();
        Set<CellAddress> onStack = new HashSet<>();
        List<List<CellAddress>> result = new ArrayList<>();
        int counter = 0;

        for (CellAddress start : nodes) {
            if (index.containsKey(start)) continue;
            Deque<Frame> calls = new ArrayDeque<>();
            index.put(start, counter);
            low.put(start, counter++);
            stack.push(start);
            onStack.add(start);
            calls.push(new Frame(start, edges.apply(start).iterator()));

            while (!calls.isEmpty()) {
                Frame frame = calls.peek();
                if (frame.edges().hasNext()) {
                    CellAddress next = frame.edges().next();
                    if (!index.containsKey(next)) {
                        index.put(next, counter);
                        low.put(next, counter++);
                        stack.push(next);
                        onStack.add(next);
                        calls.push(new Frame(next, edges.apply(next).iterator()));
                    } else if (onStack.contains(next)) {
                        low.put(frame.node(), Math.min(low.get(frame.node()), index.get(next)));
                    }
                    continue;
                }

                calls.pop();
                CellAddress node = frame.node();
                if (low.get(node).equals(index.get(node))) {
                    List<CellAddress> component = new ArrayList<>();
                    CellAddress member;
                    do {
                        member = stack.pop();
                        onStack.remove(member);
                        component.add(member);
                    } while (!member.equals(node));
                    result.add(component);
                }
                Frame parent = calls.peek();
                if (parent != null) {
                    low.put(parent.node(), Math.min(low.get(parent.node()), low.get(node)));
                }
            }
        }
        return result;
    }
}
