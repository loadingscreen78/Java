package cellar.formula;

import cellar.core.ErrorCode;
import cellar.core.Value;

/** Spreadsheet type coercion. Every method throws {@link FormulaException} when it meets an error value. */
final class Coerce {

    private static final double EPSILON = 1e-12;

    private Coerce() {}

    static double number(Value v) {
        return switch (v) {
            case Value.Num n -> n.value();
            case Value.Empty e -> 0;
            case Value.Bool b -> b.value() ? 1 : 0;
            case Value.Text t -> Literals.parseNumber(t.value()).orElseThrow(() -> new FormulaException(
                    ErrorCode.VALUE, "Expected a number but found the text \"" + abbreviate(t.value()) + "\""));
            case Value.Err err -> throw new FormulaException(err);
        };
    }

    static String text(Value v) {
        return switch (v) {
            case Value.Err err -> throw new FormulaException(err);
            default -> v.display();
        };
    }

    static boolean bool(Value v) {
        return switch (v) {
            case Value.Bool b -> b.value();
            case Value.Num n -> n.value() != 0;
            case Value.Empty e -> false;
            case Value.Text t -> {
                if (t.value().equalsIgnoreCase("TRUE")) yield true;
                if (t.value().equalsIgnoreCase("FALSE")) yield false;
                throw new FormulaException(ErrorCode.VALUE,
                        "Expected TRUE or FALSE but found the text \"" + abbreviate(t.value()) + "\"");
            }
            case Value.Err err -> throw new FormulaException(err);
        };
    }

    static Value check(Value v) {
        if (v instanceof Value.Err err) throw new FormulaException(err);
        return v;
    }

    /**
     * Total order used by comparison operators, MATCH and VLOOKUP: numbers sort before text,
     * text before booleans. Text compares case-insensitively; numbers tolerate float noise, so
     * {@code 0.1 + 0.2 = 0.3} is TRUE.
     */
    static int compare(Value a, Value b) {
        check(a);
        check(b);
        if (a instanceof Value.Empty) a = blankLike(b);
        if (b instanceof Value.Empty) b = blankLike(a);
        int rankA = rank(a);
        int rankB = rank(b);
        if (rankA != rankB) return Integer.compare(rankA, rankB);
        return switch (a) {
            case Value.Num x -> compareNumbers(x.value(), ((Value.Num) b).value());
            case Value.Text x -> x.value().compareToIgnoreCase(((Value.Text) b).value());
            case Value.Bool x -> Boolean.compare(x.value(), ((Value.Bool) b).value());
            default -> 0;
        };
    }

    static int compareNumbers(double x, double y) {
        double scale = Math.max(1, Math.max(Math.abs(x), Math.abs(y)));
        if (Math.abs(x - y) <= EPSILON * scale) return 0;
        return x < y ? -1 : 1;
    }

    private static Value blankLike(Value other) {
        return switch (other) {
            case Value.Text t -> new Value.Text("");
            case Value.Bool b -> new Value.Bool(false);
            default -> new Value.Num(0);
        };
    }

    private static int rank(Value v) {
        return switch (v) {
            case Value.Text t -> 1;
            case Value.Bool b -> 2;
            default -> 0;
        };
    }

    static String abbreviate(String s) {
        return s.length() <= 24 ? s : s.substring(0, 23) + "…";
    }
}
