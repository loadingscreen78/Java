package cellar.formula;

import cellar.core.CellAddress;
import cellar.core.Value;

import java.util.ArrayList;
import java.util.List;

/** The syntax tree of a formula. */
public sealed interface Expr {

    record Literal(Value value) implements Expr {}

    record Ref(CellAddress address) implements Expr {
        @Override
        public String toString() {
            return address.toString();
        }
    }

    /** A rectangular block of cells, always stored top-left to bottom-right. */
    record Range(CellAddress from, CellAddress to) implements Expr {
        public Range {
            CellAddress a = from;
            CellAddress b = to;
            from = new CellAddress(Math.min(a.col(), b.col()), Math.min(a.row(), b.row()));
            to = new CellAddress(Math.max(a.col(), b.col()), Math.max(a.row(), b.row()));
        }

        public int width() {
            return to.col() - from.col() + 1;
        }

        public int height() {
            return to.row() - from.row() + 1;
        }

        public CellAddress at(int rowOffset, int colOffset) {
            return from.offset(colOffset, rowOffset);
        }

        /** Row-major, which is the order SUM, MATCH and friends walk a range. */
        public List<CellAddress> cells() {
            List<CellAddress> out = new ArrayList<>(width() * height());
            for (int r = from.row(); r <= to.row(); r++) {
                for (int c = from.col(); c <= to.col(); c++) out.add(new CellAddress(c, r));
            }
            return out;
        }

        @Override
        public String toString() {
            return from + ":" + to;
        }
    }

    record Unary(UnaryOp op, Expr operand) implements Expr {}

    record Binary(BinaryOp op, Expr left, Expr right) implements Expr {}

    record Call(String name, List<Expr> args) implements Expr {}

    enum UnaryOp { NEGATE, PLUS, PERCENT }

    /** Binding powers for the Pratt parser. Right-associative operators bind tighter on the left. */
    enum BinaryOp {
        EQ("=", 1, 2), NEQ("<>", 1, 2), LT("<", 1, 2), LTE("<=", 1, 2), GT(">", 1, 2), GTE(">=", 1, 2),
        CONCAT("&", 3, 4),
        ADD("+", 5, 6), SUB("-", 5, 6),
        MUL("*", 7, 8), DIV("/", 7, 8),
        POW("^", 10, 9);

        final String symbol;
        final int leftPower;
        final int rightPower;

        BinaryOp(String symbol, int leftPower, int rightPower) {
            this.symbol = symbol;
            this.leftPower = leftPower;
            this.rightPower = rightPower;
        }
    }

    /** Every {@link Ref} and {@link Range} in source order. */
    default List<Expr> references() {
        List<Expr> out = new ArrayList<>();
        collect(this, out);
        return out;
    }

    private static void collect(Expr expr, List<Expr> out) {
        switch (expr) {
            case Ref r -> out.add(r);
            case Range r -> out.add(r);
            case Unary u -> collect(u.operand(), out);
            case Binary b -> {
                collect(b.left(), out);
                collect(b.right(), out);
            }
            case Call c -> c.args().forEach(arg -> collect(arg, out));
            case Literal l -> { }
        }
    }
}
