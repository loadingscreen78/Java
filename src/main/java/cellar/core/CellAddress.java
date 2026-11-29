package cellar.core;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A zero-based cell position. {@code A1} is column 0, row 0.
 */
public record CellAddress(int col, int row) implements Comparable<CellAddress> {

    private static final Pattern A1 = Pattern.compile("\\$?([A-Za-z]{1,3})\\$?([0-9]{1,7})");

    public CellAddress {
        if (col < 0 || row < 0) {
            throw new IllegalArgumentException("Cell coordinates cannot be negative: " + col + "," + row);
        }
    }

    /** Parses {@code B12} or {@code $B$12}. Throws if the text is not a cell reference. */
    public static CellAddress parse(String text) {
        return tryParse(text).orElseThrow(
                () -> new IllegalArgumentException("Not a cell reference: " + text));
    }

    public static Optional<CellAddress> tryParse(String text) {
        if (text == null) return Optional.empty();
        Matcher m = A1.matcher(text.trim());
        if (!m.matches()) return Optional.empty();
        int row = Integer.parseInt(m.group(2));
        if (row < 1) return Optional.empty();
        return Optional.of(new CellAddress(columnIndex(m.group(1)), row - 1));
    }

    /** {@code A} → 0, {@code Z} → 25, {@code AA} → 26. */
    public static int columnIndex(String letters) {
        int col = 0;
        for (char ch : letters.toUpperCase(Locale.ROOT).toCharArray()) {
            if (ch < 'A' || ch > 'Z') throw new IllegalArgumentException("Not a column: " + letters);
            col = col * 26 + (ch - 'A' + 1);
        }
        return col - 1;
    }

    /** 0 → {@code A}, 25 → {@code Z}, 26 → {@code AA}. */
    public static String columnName(int col) {
        StringBuilder sb = new StringBuilder();
        int n = col + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            sb.append((char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return sb.reverse().toString();
    }

    public CellAddress offset(int dCol, int dRow) {
        return new CellAddress(col + dCol, row + dRow);
    }

    @Override
    public int compareTo(CellAddress other) {
        int byRow = Integer.compare(row, other.row);
        return byRow != 0 ? byRow : Integer.compare(col, other.col);
    }

    @Override
    public String toString() {
        return columnName(col) + (row + 1);
    }
}
