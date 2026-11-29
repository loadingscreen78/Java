package cellar.formula;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Walks a formula's syntax tree. Reads other cells through the lookup it is given. */
public final class Evaluator {

    static final int MAX_TEXT_LENGTH = 32_767;

    /** An argument after ranges are flattened. References behave like ranges: blanks and text are skipped. */
    record Arg(Value value, boolean fromReference) {}

    private final Function<CellAddress, Value> cells;

    public Evaluator(Function<CellAddress, Value> cells) {
        this.cells = cells;
    }

    /** Evaluates a whole formula. Never throws: failures come back as error values. */
    public Value evaluate(Expr expr) {
        try {
            return eval(expr);
        } catch (FormulaException e) {
            return e.toError();
        }
    }

    Value eval(Expr expr) {
        return switch (expr) {
            case Expr.Literal l -> l.value();
            case Expr.Ref r -> cells.apply(r.address());
            case Expr.Range r -> throw new FormulaException(ErrorCode.VALUE,
                    "The range " + r + " needs a function around it, such as SUM(" + r + ")");
            case Expr.Unary u -> unary(u);
            case Expr.Binary b -> binary(b);
            case Expr.Call c -> Functions.get(c.name()).invoke(c.args(), this);
        };
    }

    Value cell(CellAddress address) {
        return cells.apply(address);
    }

    List<Arg> expand(List<Expr> args) {
        List<Arg> out = new ArrayList<>();
        for (Expr arg : args) {
            switch (arg) {
                case Expr.Range r -> r.cells().forEach(a -> out.add(new Arg(cells.apply(a), true)));
                case Expr.Ref r -> out.add(new Arg(cells.apply(r.address()), true));
                default -> out.add(new Arg(eval(arg), false));
            }
        }
        return out;
    }

    private Value unary(Expr.Unary u) {
        double x = Coerce.number(eval(u.operand()));
        return switch (u.op()) {
            case NEGATE -> Value.num(-x);
            case PLUS -> Value.num(x);
            case PERCENT -> Value.num(x / 100);
        };
    }

    private Value binary(Expr.Binary b) {
        Value left = eval(b.left());
        Value right = eval(b.right());
        return switch (b.op()) {
            case ADD -> Value.num(Coerce.number(left) + Coerce.number(right));
            case SUB -> Value.num(Coerce.number(left) - Coerce.number(right));
            case MUL -> Value.num(Coerce.number(left) * Coerce.number(right));
            case DIV -> {
                double n = Coerce.number(left);
                double d = Coerce.number(right);
                if (d == 0) throw new FormulaException(ErrorCode.DIV_ZERO, "Division by zero");
                yield Value.num(n / d);
            }
            case POW -> {
                double base = Coerce.number(left);
                double exp = Coerce.number(right);
                if (base == 0 && exp <= 0) {
                    throw new FormulaException(ErrorCode.NUM, "0 cannot be raised to a power of zero or less");
                }
                yield Value.num(Math.pow(base, exp));
            }
            case CONCAT -> text(Coerce.text(left) + Coerce.text(right));
            case EQ -> new Value.Bool(Coerce.compare(left, right) == 0);
            case NEQ -> new Value.Bool(Coerce.compare(left, right) != 0);
            case LT -> new Value.Bool(Coerce.compare(left, right) < 0);
            case LTE -> new Value.Bool(Coerce.compare(left, right) <= 0);
            case GT -> new Value.Bool(Coerce.compare(left, right) > 0);
            case GTE -> new Value.Bool(Coerce.compare(left, right) >= 0);
        };
    }

    static Value text(String s) {
        if (s.length() > MAX_TEXT_LENGTH) {
            throw new FormulaException(ErrorCode.VALUE, "Text longer than " + MAX_TEXT_LENGTH + " characters");
        }
        return new Value.Text(s);
    }
}
