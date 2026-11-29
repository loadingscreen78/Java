package cellar.core;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Everything a cell can evaluate to. Sealed, so every {@code switch} over a value is checked
 * for exhaustiveness by the compiler.
 */
public sealed interface Value {

    Value EMPTY = new Empty();

    record Num(double value) implements Value {}

    record Text(String value) implements Value {}

    record Bool(boolean value) implements Value {}

    record Err(ErrorCode code, String message) implements Value {}

    record Empty() implements Value {}

    /** Wraps a double, turning NaN and infinities into {@code #NUM!}. */
    static Value num(double value) {
        if (Double.isFinite(value)) return new Num(value == 0 ? 0.0 : value);
        return new Err(ErrorCode.NUM, "The result is too large or not a real number");
    }

    default String kind() {
        return switch (this) {
            case Num n -> "number";
            case Text t -> "text";
            case Bool b -> "boolean";
            case Err e -> "error";
            case Empty e -> "empty";
        };
    }

    default String display() {
        return switch (this) {
            case Num n -> formatNumber(n.value());
            case Text t -> t.value();
            case Bool b -> b.value() ? "TRUE" : "FALSE";
            case Err e -> e.code().label();
            case Empty e -> "";
        };
    }

    /** Twelve significant digits, no trailing zeros, no scientific notation for everyday sizes. */
    static String formatNumber(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        BigDecimal rounded = new BigDecimal(v)
                .round(new MathContext(12, RoundingMode.HALF_EVEN))
                .stripTrailingZeros();
        double magnitude = Math.abs(v);
        return magnitude < 1e-6 || magnitude >= 1e15 ? rounded.toString() : rounded.toPlainString();
    }
}
