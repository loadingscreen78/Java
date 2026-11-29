package cellar.formula;

import cellar.core.Value;

import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Interprets what a user typed into a cell that is not a formula. */
public final class Literals {

    private static final Pattern NUMBER = Pattern.compile(
            "[+-]?(?:(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private static final Pattern PERCENT = Pattern.compile("([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))\\s*%");

    private Literals() {}

    /**
     * {@code 1,240.5} is a number, {@code 12%} is 0.12, {@code true} is a boolean, and a leading
     * apostrophe forces text, so {@code '0042} stays {@code 0042}.
     */
    public static Value parse(String raw) {
        if (raw.startsWith("'")) return new Value.Text(raw.substring(1));
        OptionalDouble number = parseNumber(raw);
        if (number.isPresent()) return Value.num(number.getAsDouble());
        String trimmed = raw.strip().toUpperCase(Locale.ROOT);
        if (trimmed.equals("TRUE")) return new Value.Bool(true);
        if (trimmed.equals("FALSE")) return new Value.Bool(false);
        return new Value.Text(raw);
    }

    /** Strict number parsing: no NaN, no hex, no Java suffixes like {@code 1d}. */
    public static OptionalDouble parseNumber(String text) {
        String s = text.strip();
        if (s.isEmpty()) return OptionalDouble.empty();
        if (NUMBER.matcher(s).matches()) return OptionalDouble.of(Double.parseDouble(s.replace(",", "")));
        Matcher pct = PERCENT.matcher(s);
        if (pct.matches()) return OptionalDouble.of(Double.parseDouble(pct.group(1)) / 100);
        return OptionalDouble.empty();
    }
}
