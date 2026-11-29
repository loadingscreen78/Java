package cellar.formula;

import cellar.core.CellAddress;
import cellar.formula.Lexer.Token;
import cellar.formula.Lexer.Type;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites the references inside formula text, which is what copy, paste and fill-down need.
 * Works on tokens, so the user's spacing and the contents of strings are left alone.
 */
public final class References {

    private static final Pattern REF = Pattern.compile("(\\$?)([A-Za-z]{1,3})(\\$?)([0-9]{1,7})");
    private static final String BROKEN = "#REF!";

    private References() {}

    /**
     * Moves every relative reference by {@code (dCol, dRow)}. Parts anchored with {@code $} stay put.
     * A reference pushed off the sheet becomes {@code #REF!}, as it does in other spreadsheets.
     */
    public static String shift(String raw, int dCol, int dRow, int cols, int rows) {
        if (!raw.startsWith("=") || (dCol == 0 && dRow == 0)) return raw;
        String body = raw.substring(1);
        List<Token> tokens;
        try {
            tokens = Lexer.tokenize(body);
        } catch (FormulaException e) {
            return raw; // leave broken formulas as typed
        }
        StringBuilder out = new StringBuilder("=");
        int copied = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (!isReference(tokens, i)) continue;

            boolean range = i + 2 < tokens.size()
                    && tokens.get(i + 1).type() == Type.COLON
                    && isReference(tokens, i + 2);
            Token last = range ? tokens.get(i + 2) : token;

            String first = move(token.text(), dCol, dRow, cols, rows);
            String replacement = first;
            if (range) {
                String second = move(last.text(), dCol, dRow, cols, rows);
                replacement = first.equals(BROKEN) || second.equals(BROKEN) ? BROKEN : first + ":" + second;
            }
            out.append(body, copied, token.start()).append(replacement);
            copied = last.end();
            if (range) i += 2;
        }
        return out.append(body.substring(copied)).toString();
    }

    private static boolean isReference(List<Token> tokens, int i) {
        Token token = tokens.get(i);
        if (token.type() != Type.IDENT) return false;
        if (i + 1 < tokens.size() && tokens.get(i + 1).type() == Type.LPAREN) return false; // function name
        return REF.matcher(token.text()).matches();
    }

    private static String move(String ref, int dCol, int dRow, int cols, int rows) {
        Matcher m = REF.matcher(ref);
        if (!m.matches()) return ref;
        boolean fixedCol = !m.group(1).isEmpty();
        boolean fixedRow = !m.group(3).isEmpty();
        int col = CellAddress.columnIndex(m.group(2)) + (fixedCol ? 0 : dCol);
        int row = Integer.parseInt(m.group(4)) - 1 + (fixedRow ? 0 : dRow);
        if (col < 0 || row < 0 || col >= cols || row >= rows) return BROKEN;
        return (fixedCol ? "$" : "") + CellAddress.columnName(col) + (fixedRow ? "$" : "") + (row + 1);
    }
}
