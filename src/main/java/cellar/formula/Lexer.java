package cellar.formula;

import cellar.core.ErrorCode;

import java.util.ArrayList;
import java.util.List;

/** Turns formula text (without the leading {@code =}) into tokens that remember where they came from. */
final class Lexer {

    enum Type {
        NUMBER, STRING, IDENT, ERROR,
        LPAREN, RPAREN, COMMA, COLON,
        PLUS, MINUS, STAR, SLASH, CARET, AMP, PERCENT,
        EQ, NEQ, LT, LTE, GT, GTE,
        EOF
    }

    /** {@code start} and {@code end} index into the source; {@code text} is the cooked value. */
    record Token(Type type, String text, int start, int end) {}

    private final String src;
    private int pos;

    private Lexer(String src) {
        this.src = src;
    }

    static List<Token> tokenize(String src) {
        return new Lexer(src).run();
    }

    private List<Token> run() {
        List<Token> tokens = new ArrayList<>();
        while (true) {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
            if (pos >= src.length()) {
                tokens.add(new Token(Type.EOF, "", pos, pos));
                return tokens;
            }
            int start = pos;
            char c = src.charAt(pos);
            if (isDigit(c) || (c == '.' && pos + 1 < src.length() && isDigit(src.charAt(pos + 1)))) {
                tokens.add(number(start));
            } else if (c == '"') {
                tokens.add(string(start));
            } else if (Character.isLetter(c) || c == '_' || c == '$') {
                tokens.add(identifier(start));
            } else if (c == '#') {
                tokens.add(errorLiteral(start));
            } else {
                tokens.add(symbol(start, c));
            }
        }
    }

    private Token number(int start) {
        digits();
        if (pos < src.length() && src.charAt(pos) == '.') {
            pos++;
            digits();
        }
        if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            int save = pos++;
            if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
            if (pos < src.length() && isDigit(src.charAt(pos))) digits();
            else pos = save;
        }
        return new Token(Type.NUMBER, src.substring(start, pos), start, pos);
    }

    private Token string(int start) {
        pos++; // opening quote
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= src.length()) {
                throw new FormulaException(ErrorCode.PARSE,
                        "The text starting at column " + column(start) + " is missing its closing quote");
            }
            char c = src.charAt(pos++);
            if (c == '"') {
                if (pos < src.length() && src.charAt(pos) == '"') { // "" is an escaped quote
                    sb.append('"');
                    pos++;
                    continue;
                }
                return new Token(Type.STRING, sb.toString(), start, pos);
            }
            sb.append(c);
        }
    }

    private Token identifier(int start) {
        pos++;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '$') pos++;
            else break;
        }
        return new Token(Type.IDENT, src.substring(start, pos), start, pos);
    }

    private Token errorLiteral(int start) {
        pos++;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '/')) pos++;
        if (pos < src.length() && (src.charAt(pos) == '!' || src.charAt(pos) == '?')) pos++;
        String text = src.substring(start, pos);
        if (ErrorCode.fromLabel(text) == null) {
            throw new FormulaException(ErrorCode.PARSE, "Unknown error value " + text);
        }
        return new Token(Type.ERROR, text.toUpperCase(), start, pos);
    }

    private Token symbol(int start, char c) {
        pos++;
        Type type = switch (c) {
            case '(' -> Type.LPAREN;
            case ')' -> Type.RPAREN;
            case ',' -> Type.COMMA;
            case ':' -> Type.COLON;
            case '+' -> Type.PLUS;
            case '-' -> Type.MINUS;
            case '*' -> Type.STAR;
            case '/' -> Type.SLASH;
            case '^' -> Type.CARET;
            case '&' -> Type.AMP;
            case '%' -> Type.PERCENT;
            case '=' -> Type.EQ;
            case '<' -> {
                if (consume('=')) yield Type.LTE;
                if (consume('>')) yield Type.NEQ;
                yield Type.LT;
            }
            case '>' -> consume('=') ? Type.GTE : Type.GT;
            default -> throw new FormulaException(ErrorCode.PARSE,
                    "Unexpected character '" + c + "' at column " + column(start));
        };
        return new Token(type, src.substring(start, pos), start, pos);
    }

    private boolean consume(char expected) {
        if (pos < src.length() && src.charAt(pos) == expected) {
            pos++;
            return true;
        }
        return false;
    }

    private void digits() {
        while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Columns are reported as the user sees them: 1-based, counting the leading {@code =}. */
    static int column(int index) {
        return index + 2;
    }
}
