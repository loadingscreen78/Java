package cellar.formula;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** The built-in function library. Each entry documents itself, which is what the UI's reference panel shows. */
public final class Functions {

    public enum Category {
        MATH("Math"), STATISTICS("Statistics"), LOGIC("Logic"), TEXT("Text"), LOOKUP("Lookup");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    @FunctionalInterface
    public interface Impl {
        Value apply(List<Expr> args, Evaluator ev);
    }

    public record Definition(String name, Category category, String signature, String summary,
                             int minArgs, int maxArgs, Impl impl) {

        static final int MANY = 255;

        Value invoke(List<Expr> args, Evaluator ev) {
            return impl.apply(args, ev);
        }

        void checkArity(int count) {
            if (count >= minArgs && count <= maxArgs) return;
            String expected;
            if (minArgs == maxArgs) expected = plural(minArgs, "argument");
            else if (maxArgs == MANY) expected = "at least " + plural(minArgs, "argument");
            else expected = minArgs + " to " + maxArgs + " arguments";
            throw new FormulaException(ErrorCode.PARSE, name + " takes " + expected + ", but got " + count);
        }

        private static String plural(int n, String word) {
            return n + " " + word + (n == 1 ? "" : "s");
        }
    }

    private static final int MANY = Definition.MANY;
    private static final Map<String, Definition> REGISTRY = new LinkedHashMap<>();

    private Functions() {}

    public static Optional<Definition> find(String name) {
        return Optional.ofNullable(REGISTRY.get(name.toUpperCase(Locale.ROOT)));
    }

    public static Collection<Definition> all() {
        return Collections.unmodifiableCollection(REGISTRY.values());
    }

    static Definition get(String name) {
        return find(name).orElseThrow(() -> new FormulaException(ErrorCode.NAME, "There is no function called " + name));
    }

    private static void define(String name, Category category, String signature, String summary,
                               int min, int max, Impl impl) {
        REGISTRY.put(name, new Definition(name, category, signature, summary, min, max, impl));
    }

    static {
        // ---- Math -------------------------------------------------------------------------------
        define("SUM", Category.MATH, "SUM(value, …)",
                "Adds numbers. Text and blanks inside ranges are skipped.", 1, MANY,
                (a, ev) -> Value.num(sum(numbers(a, ev))));
        define("PRODUCT", Category.MATH, "PRODUCT(value, …)",
                "Multiplies numbers together.", 1, MANY, (a, ev) -> {
                    double[] xs = numbers(a, ev);
                    if (xs.length == 0) return Value.num(0);
                    double p = 1;
                    for (double x : xs) p *= x;
                    return Value.num(p);
                });
        define("ROUND", Category.MATH, "ROUND(number, [digits])",
                "Rounds half away from zero. Negative digits round to tens, hundreds and so on.", 1, 2,
                (a, ev) -> Value.num(round(num(a, 0, ev), a.size() > 1 ? (int) num(a, 1, ev) : 0)));
        define("ABS", Category.MATH, "ABS(number)", "The number without its sign.", 1, 1,
                (a, ev) -> Value.num(Math.abs(num(a, 0, ev))));
        define("SQRT", Category.MATH, "SQRT(number)", "The positive square root.", 1, 1, (a, ev) -> {
            double x = num(a, 0, ev);
            if (x < 0) throw new FormulaException(ErrorCode.NUM, "SQRT needs a number that is not negative");
            return Value.num(Math.sqrt(x));
        });
        define("POWER", Category.MATH, "POWER(base, exponent)", "Raises a number to a power, like ^.", 2, 2,
                (a, ev) -> {
                    double base = num(a, 0, ev);
                    double exp = num(a, 1, ev);
                    if (base == 0 && exp <= 0) {
                        throw new FormulaException(ErrorCode.NUM, "0 cannot be raised to a power of zero or less");
                    }
                    return Value.num(Math.pow(base, exp));
                });
        define("MOD", Category.MATH, "MOD(number, divisor)",
                "The remainder after division. It takes the sign of the divisor.", 2, 2, (a, ev) -> {
                    double n = num(a, 0, ev);
                    double d = num(a, 1, ev);
                    if (d == 0) throw new FormulaException(ErrorCode.DIV_ZERO, "MOD by zero");
                    return Value.num(n - d * Math.floor(n / d));
                });
        define("INT", Category.MATH, "INT(number)", "Rounds down to the nearest whole number.", 1, 1,
                (a, ev) -> Value.num(Math.floor(num(a, 0, ev))));
        define("PI", Category.MATH, "PI()", "The constant π to fifteen digits.", 0, 0,
                (a, ev) -> Value.num(Math.PI));

        // ---- Statistics -------------------------------------------------------------------------
        define("AVERAGE", Category.STATISTICS, "AVERAGE(value, …)", "The arithmetic mean.", 1, MANY, (a, ev) -> {
            double[] xs = numbers(a, ev);
            if (xs.length == 0) throw new FormulaException(ErrorCode.DIV_ZERO, "AVERAGE found no numbers");
            return Value.num(sum(xs) / xs.length);
        });
        define("MIN", Category.STATISTICS, "MIN(value, …)", "The smallest number, or 0 if there are none.", 1, MANY,
                (a, ev) -> Value.num(Arrays.stream(numbers(a, ev)).min().orElse(0)));
        define("MAX", Category.STATISTICS, "MAX(value, …)", "The largest number, or 0 if there are none.", 1, MANY,
                (a, ev) -> Value.num(Arrays.stream(numbers(a, ev)).max().orElse(0)));
        define("MEDIAN", Category.STATISTICS, "MEDIAN(value, …)", "The middle number once sorted.", 1, MANY, (a, ev) -> {
            double[] xs = numbers(a, ev);
            if (xs.length == 0) throw new FormulaException(ErrorCode.NUM, "MEDIAN found no numbers");
            Arrays.sort(xs);
            int mid = xs.length / 2;
            return Value.num(xs.length % 2 == 1 ? xs[mid] : (xs[mid - 1] + xs[mid]) / 2);
        });
        define("COUNT", Category.STATISTICS, "COUNT(value, …)", "How many values are numbers.", 1, MANY, (a, ev) -> {
            int n = 0;
            for (Evaluator.Arg arg : ev.expand(a)) {
                Value v = arg.value();
                if (v instanceof Value.Num) n++;
                else if (!arg.fromReference() && v instanceof Value.Text t && Literals.parseNumber(t.value()).isPresent()) n++;
            }
            return Value.num(n);
        });
        define("COUNTA", Category.STATISTICS, "COUNTA(value, …)", "How many values are not blank.", 1, MANY,
                (a, ev) -> Value.num(ev.expand(a).stream().filter(x -> !(x.value() instanceof Value.Empty)).count()));
        define("COUNTIF", Category.STATISTICS, "COUNTIF(range, criterion)",
                "Counts cells that match, such as \">100\", \"busy\" or \"b*\".", 2, 2, (a, ev) -> {
                    Expr.Range range = range(a, 0, "COUNTIF");
                    Predicate<Value> matches = criterion(scalar(a, 1, ev));
                    return Value.num(range.cells().stream().map(ev::cell).filter(matches).count());
                });
        define("SUMIF", Category.STATISTICS, "SUMIF(range, criterion, [sum_range])",
                "Adds the cells whose neighbours in the first range match.", 2, 3, (a, ev) -> {
                    Expr.Range range = range(a, 0, "SUMIF");
                    Expr.Range sumRange = a.size() > 2 ? range(a, 2, "SUMIF") : range;
                    Predicate<Value> matches = criterion(scalar(a, 1, ev));
                    double total = 0;
                    for (int r = 0; r < range.height(); r++) {
                        for (int c = 0; c < range.width(); c++) {
                            if (!matches.test(ev.cell(range.at(r, c)))) continue;
                            if (Coerce.check(ev.cell(sumRange.at(r, c))) instanceof Value.Num n) total += n.value();
                        }
                    }
                    return Value.num(total);
                });

        // ---- Logic ------------------------------------------------------------------------------
        define("IF", Category.LOGIC, "IF(condition, then, [otherwise])",
                "Chooses between two values. Only the chosen branch is evaluated.", 2, 3, (a, ev) -> {
                    if (Coerce.bool(scalar(a, 0, ev))) return ev.eval(a.get(1));
                    return a.size() > 2 ? ev.eval(a.get(2)) : new Value.Bool(false);
                });
        define("AND", Category.LOGIC, "AND(condition, …)", "TRUE when every condition is TRUE.", 1, MANY,
                (a, ev) -> new Value.Bool(logical(a, ev, true)));
        define("OR", Category.LOGIC, "OR(condition, …)", "TRUE when any condition is TRUE.", 1, MANY,
                (a, ev) -> new Value.Bool(logical(a, ev, false)));
        define("NOT", Category.LOGIC, "NOT(condition)", "Flips TRUE and FALSE.", 1, 1,
                (a, ev) -> new Value.Bool(!Coerce.bool(scalar(a, 0, ev))));
        define("IFERROR", Category.LOGIC, "IFERROR(value, fallback)",
                "The value, or the fallback if the value is any error.", 2, 2, (a, ev) -> {
                    try {
                        Value v = ev.eval(a.get(0));
                        if (!(v instanceof Value.Err)) return v;
                    } catch (FormulaException ignored) {
                        // fall through to the fallback
                    }
                    return ev.eval(a.get(1));
                });
        define("ISBLANK", Category.LOGIC, "ISBLANK(value)", "TRUE for an empty cell.", 1, 1,
                (a, ev) -> new Value.Bool(probe(a, ev) instanceof Value.Empty));
        define("ISNUMBER", Category.LOGIC, "ISNUMBER(value)", "TRUE for a number.", 1, 1,
                (a, ev) -> new Value.Bool(probe(a, ev) instanceof Value.Num));
        define("ISTEXT", Category.LOGIC, "ISTEXT(value)", "TRUE for text.", 1, 1,
                (a, ev) -> new Value.Bool(probe(a, ev) instanceof Value.Text));
        define("ISERROR", Category.LOGIC, "ISERROR(value)", "TRUE for any error value.", 1, 1,
                (a, ev) -> new Value.Bool(probe(a, ev) instanceof Value.Err));

        // ---- Text -------------------------------------------------------------------------------
        define("CONCAT", Category.TEXT, "CONCAT(text, …)", "Joins values into one piece of text.", 1, MANY, (a, ev) -> {
            StringBuilder sb = new StringBuilder();
            for (Evaluator.Arg arg : ev.expand(a)) {
                sb.append(Coerce.text(arg.value()));
                if (sb.length() > Evaluator.MAX_TEXT_LENGTH) break;
            }
            return Evaluator.text(sb.toString());
        });
        define("LEN", Category.TEXT, "LEN(text)", "The number of characters.", 1, 1, (a, ev) -> {
            String s = str(a, 0, ev);
            return Value.num(s.codePointCount(0, s.length()));
        });
        define("UPPER", Category.TEXT, "UPPER(text)", "Capital letters.", 1, 1,
                (a, ev) -> new Value.Text(str(a, 0, ev).toUpperCase(Locale.ROOT)));
        define("LOWER", Category.TEXT, "LOWER(text)", "Small letters.", 1, 1,
                (a, ev) -> new Value.Text(str(a, 0, ev).toLowerCase(Locale.ROOT)));
        define("TRIM", Category.TEXT, "TRIM(text)", "Removes outer spaces and squeezes runs of spaces.", 1, 1,
                (a, ev) -> new Value.Text(str(a, 0, ev).strip().replaceAll("\\s{2,}", " ")));
        define("LEFT", Category.TEXT, "LEFT(text, [count])", "The first characters.", 1, 2, (a, ev) -> {
            String s = str(a, 0, ev);
            int n = a.size() > 1 ? count(a, 1, ev, "LEFT") : 1;
            return new Value.Text(substring(s, 0, n));
        });
        define("RIGHT", Category.TEXT, "RIGHT(text, [count])", "The last characters.", 1, 2, (a, ev) -> {
            String s = str(a, 0, ev);
            int n = a.size() > 1 ? count(a, 1, ev, "RIGHT") : 1;
            int length = s.codePointCount(0, s.length());
            return new Value.Text(substring(s, Math.max(0, length - n), n));
        });
        define("MID", Category.TEXT, "MID(text, start, count)", "Characters from the middle, counting from 1.", 3, 3,
                (a, ev) -> {
                    String s = str(a, 0, ev);
                    int start = (int) num(a, 1, ev);
                    if (start < 1) throw new FormulaException(ErrorCode.VALUE, "MID starts counting at 1");
                    return new Value.Text(substring(s, start - 1, count(a, 2, ev, "MID")));
                });
        define("REPT", Category.TEXT, "REPT(text, times)", "Repeats text. Handy for in-cell bar charts.", 2, 2,
                (a, ev) -> {
                    String s = str(a, 0, ev);
                    int times = count(a, 1, ev, "REPT");
                    if ((long) s.length() * times > Evaluator.MAX_TEXT_LENGTH) {
                        throw new FormulaException(ErrorCode.VALUE, "REPT would make text that is too long");
                    }
                    return new Value.Text(s.repeat(times));
                });

        // ---- Lookup -----------------------------------------------------------------------------
        define("INDEX", Category.LOOKUP, "INDEX(range, row, [column])",
                "The value at a position inside a range, counting from 1.", 2, 3, (a, ev) -> {
                    Expr.Range range = range(a, 0, "INDEX");
                    int row = (int) num(a, 1, ev);
                    int col = a.size() > 2 ? (int) num(a, 2, ev) : 1;
                    if (a.size() == 2 && range.height() == 1) {
                        col = row;
                        row = 1;
                    }
                    if (row < 1 || col < 1 || row > range.height() || col > range.width()) {
                        throw new FormulaException(ErrorCode.REF, "INDEX position is outside " + range);
                    }
                    return ev.cell(range.at(row - 1, col - 1));
                });
        define("MATCH", Category.LOOKUP, "MATCH(value, range, [type])",
                "Where a value sits in a row or column. Type 0 is exact; 1 and -1 search sorted data.", 2, 3,
                (a, ev) -> {
                    Value wanted = Coerce.check(scalar(a, 0, ev));
                    Expr.Range range = range(a, 1, "MATCH");
                    if (range.width() != 1 && range.height() != 1) {
                        throw new FormulaException(ErrorCode.VALUE, "MATCH needs a single row or column");
                    }
                    int type = a.size() > 2 ? (int) Math.signum(num(a, 2, ev)) : 1;
                    List<CellAddress> cells = range.cells();
                    int found = -1;
                    for (int i = 0; i < cells.size(); i++) {
                        Value v = ev.cell(cells.get(i));
                        if (!comparable(v, wanted)) continue;
                        int cmp = Coerce.compare(v, wanted);
                        if (type == 0) {
                            if (cmp == 0) {
                                found = i;
                                break;
                            }
                        } else if (type * cmp <= 0) {
                            found = i;
                        } else {
                            break;
                        }
                    }
                    if (found < 0) throw new FormulaException(ErrorCode.NA, "MATCH found no " + wanted.display());
                    return Value.num(found + 1);
                });
        define("VLOOKUP", Category.LOOKUP, "VLOOKUP(value, range, column, [approximate])",
                "Finds a row by its first column and returns another column. Pass FALSE for an exact match.", 3, 4,
                (a, ev) -> {
                    Value wanted = Coerce.check(scalar(a, 0, ev));
                    Expr.Range range = range(a, 1, "VLOOKUP");
                    int col = (int) num(a, 2, ev);
                    boolean approximate = a.size() < 4 || Coerce.bool(scalar(a, 3, ev));
                    if (col < 1 || col > range.width()) {
                        throw new FormulaException(ErrorCode.REF, "VLOOKUP column " + col + " is outside " + range);
                    }
                    int found = -1;
                    for (int r = 0; r < range.height(); r++) {
                        Value v = ev.cell(range.at(r, 0));
                        if (!comparable(v, wanted)) continue;
                        int cmp = Coerce.compare(v, wanted);
                        if (!approximate) {
                            if (cmp == 0) {
                                found = r;
                                break;
                            }
                        } else if (cmp <= 0) {
                            found = r;
                        } else {
                            break;
                        }
                    }
                    if (found < 0) throw new FormulaException(ErrorCode.NA, "VLOOKUP found no " + wanted.display());
                    return ev.cell(range.at(found, col - 1));
                });
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Value scalar(List<Expr> args, int i, Evaluator ev) {
        return ev.eval(args.get(i));
    }

    private static double num(List<Expr> args, int i, Evaluator ev) {
        return Coerce.number(ev.eval(args.get(i)));
    }

    private static String str(List<Expr> args, int i, Evaluator ev) {
        return Coerce.text(ev.eval(args.get(i)));
    }

    private static int count(List<Expr> args, int i, Evaluator ev, String fn) {
        double n = num(args, i, ev);
        if (n < 0) throw new FormulaException(ErrorCode.VALUE, fn + " cannot take a negative count");
        return (int) Math.min(n, Integer.MAX_VALUE);
    }

    /** Evaluates without letting an error escape: used by the IS* functions. */
    private static Value probe(List<Expr> args, Evaluator ev) {
        try {
            return ev.eval(args.get(0));
        } catch (FormulaException e) {
            return e.toError();
        }
    }

    private static double[] numbers(List<Expr> args, Evaluator ev) {
        List<Evaluator.Arg> expanded = ev.expand(args);
        double[] out = new double[expanded.size()];
        int n = 0;
        for (Evaluator.Arg arg : expanded) {
            Value v = Coerce.check(arg.value());
            if (arg.fromReference()) {
                if (v instanceof Value.Num x) out[n++] = x.value();
            } else {
                out[n++] = Coerce.number(v);
            }
        }
        return Arrays.copyOf(out, n);
    }

    private static double sum(double[] xs) {
        double total = 0;
        double compensation = 0; // Kahan summation keeps long columns of cents honest
        for (double x : xs) {
            double y = x - compensation;
            double t = total + y;
            compensation = (t - total) - y;
            total = t;
        }
        return total;
    }

    private static boolean logical(List<Expr> args, Evaluator ev, boolean all) {
        boolean seen = false;
        boolean result = all;
        for (Evaluator.Arg arg : ev.expand(args)) {
            Value v = Coerce.check(arg.value());
            boolean b;
            if (arg.fromReference()) {
                if (v instanceof Value.Bool x) b = x.value();
                else if (v instanceof Value.Num x) b = x.value() != 0;
                else continue;
            } else {
                b = Coerce.bool(v);
            }
            seen = true;
            result = all ? result && b : result || b;
        }
        if (!seen) throw new FormulaException(ErrorCode.VALUE, (all ? "AND" : "OR") + " found no TRUE or FALSE values");
        return result;
    }

    static double round(double x, int digits) {
        int clamped = Math.max(-15, Math.min(15, digits));
        return BigDecimal.valueOf(x).setScale(clamped, RoundingMode.HALF_UP).doubleValue();
    }

    private static Expr.Range range(List<Expr> args, int i, String fn) {
        return switch (args.get(i)) {
            case Expr.Range r -> r;
            case Expr.Ref r -> new Expr.Range(r.address(), r.address());
            default -> throw new FormulaException(ErrorCode.VALUE,
                    fn + " needs a range such as A1:A10 as argument " + (i + 1));
        };
    }

    private static boolean comparable(Value v, Value wanted) {
        return switch (v) {
            case Value.Num n -> wanted instanceof Value.Num;
            case Value.Text t -> wanted instanceof Value.Text;
            case Value.Bool b -> wanted instanceof Value.Bool;
            default -> false;
        };
    }

    private static String substring(String s, int startCodePoint, int count) {
        int length = s.codePointCount(0, s.length());
        if (startCodePoint >= length || count == 0) return "";
        int begin = s.offsetByCodePoints(0, startCodePoint);
        int end = s.offsetByCodePoints(begin, Math.min(count, length - startCodePoint));
        return s.substring(begin, end);
    }

    /** Criteria as other spreadsheets read them: {@code ">=10"}, {@code "<>done"}, {@code "b*"}, or a plain value. */
    private static Predicate<Value> criterion(Value raw) {
        Value c = Coerce.check(raw);
        String op = "=";
        Value wanted = c;
        if (c instanceof Value.Text t) {
            String s = t.value();
            for (String candidate : new String[] {"<=", ">=", "<>", "<", ">", "="}) {
                if (s.startsWith(candidate)) {
                    op = candidate;
                    s = s.substring(candidate.length());
                    break;
                }
            }
            OptionalDouble n = Literals.parseNumber(s);
            if (n.isPresent()) wanted = new Value.Num(n.getAsDouble());
            else if (s.equalsIgnoreCase("TRUE") || s.equalsIgnoreCase("FALSE")) wanted = new Value.Bool(Boolean.parseBoolean(s.toLowerCase(Locale.ROOT)));
            else wanted = new Value.Text(s);
        }
        final String operator = op;
        final Value target = wanted;
        final Pattern wildcard = target instanceof Value.Text w && w.value().matches(".*[*?].*")
                && (operator.equals("=") || operator.equals("<>")) ? wildcard(w.value()) : null;

        return v -> {
            if (v instanceof Value.Err) return false;
            if (target instanceof Value.Text w && w.value().isEmpty() && v instanceof Value.Empty) {
                return operator.equals("=");
            }
            if (wildcard != null) {
                boolean hit = v instanceof Value.Text t && wildcard.matcher(t.value()).matches();
                return operator.equals("=") == hit;
            }
            if (!comparable(v, target)) return operator.equals("<>");
            int cmp = Coerce.compare(v, target);
            return switch (operator) {
                case "=" -> cmp == 0;
                case "<>" -> cmp != 0;
                case "<" -> cmp < 0;
                case "<=" -> cmp <= 0;
                case ">" -> cmp > 0;
                default -> cmp >= 0;
            };
        };
    }

    private static Pattern wildcard(String glob) {
        StringBuilder regex = new StringBuilder();
        for (char ch : glob.toCharArray()) {
            switch (ch) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(ch)));
            }
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
    }
}
