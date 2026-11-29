package cellar.formula;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;
import cellar.formula.Expr.BinaryOp;
import cellar.formula.Expr.UnaryOp;
import cellar.formula.Lexer.Token;
import cellar.formula.Lexer.Type;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A Pratt parser. Precedence, loosest first: comparison, {@code &}, {@code + -}, {@code * /},
 * unary minus, {@code ^}, postfix {@code %}. So {@code -2^2} is {@code -4}, as in mathematics.
 */
public final class Parser {

    private static final int PREFIX_POWER = 9;
    private static final int POSTFIX_POWER = 11;
    private static final int MAX_DEPTH = 200;

    private final List<Token> tokens;
    private int index;
    private int depth;

    private Parser(List<Token> tokens) {
        this.tokens = tokens;
    }

    /** Parses formula text without its leading {@code =}. */
    public static Expr parse(String body) {
        if (body.isBlank()) throw new FormulaException(ErrorCode.PARSE, "The formula is empty");
        Parser parser = new Parser(Lexer.tokenize(body));
        Expr expr = parser.expression(0);
        Token rest = parser.peek();
        if (rest.type() != Type.EOF) throw parser.unexpected(rest);
        return expr;
    }

    private Expr expression(int minPower) {
        if (++depth > MAX_DEPTH) throw new FormulaException(ErrorCode.PARSE, "The formula is nested too deeply");
        try {
            Expr left = prefix(next());
            while (true) {
                Token token = peek();
                if (token.type() == Type.PERCENT) {
                    if (POSTFIX_POWER < minPower) break;
                    next();
                    left = new Expr.Unary(UnaryOp.PERCENT, left);
                    continue;
                }
                BinaryOp op = binaryOp(token.type());
                if (op == null || op.leftPower < minPower) break;
                next();
                left = new Expr.Binary(op, left, expression(op.rightPower));
            }
            return left;
        } finally {
            depth--;
        }
    }

    private Expr prefix(Token token) {
        return switch (token.type()) {
            case NUMBER -> new Expr.Literal(Value.num(Double.parseDouble(token.text())));
            case STRING -> new Expr.Literal(new Value.Text(token.text()));
            case ERROR -> {
                ErrorCode code = ErrorCode.fromLabel(token.text());
                yield new Expr.Literal(new Value.Err(code, code.label() + " is written into the formula"));
            }
            case MINUS -> new Expr.Unary(UnaryOp.NEGATE, expression(PREFIX_POWER));
            case PLUS -> new Expr.Unary(UnaryOp.PLUS, expression(PREFIX_POWER));
            case LPAREN -> {
                Expr inner = expression(0);
                expect(Type.RPAREN, "A ')' is missing");
                yield inner;
            }
            case IDENT -> identifier(token);
            case EOF -> throw new FormulaException(ErrorCode.PARSE, "The formula ends too early");
            default -> throw unexpected(token);
        };
    }

    private Expr identifier(Token token) {
        String name = token.text();
        String upper = name.toUpperCase(Locale.ROOT);

        if (peek().type() == Type.LPAREN) {
            next();
            Functions.Definition fn = Functions.find(upper).orElseThrow(
                    () -> new FormulaException(ErrorCode.NAME, "There is no function called " + upper));
            List<Expr> args = new ArrayList<>();
            if (peek().type() != Type.RPAREN) {
                do {
                    args.add(expression(0));
                } while (match(Type.COMMA));
            }
            expect(Type.RPAREN, "A ')' is missing after the arguments of " + upper);
            fn.checkArity(args.size());
            return new Expr.Call(upper, List.copyOf(args));
        }

        if (upper.equals("TRUE")) return new Expr.Literal(new Value.Bool(true));
        if (upper.equals("FALSE")) return new Expr.Literal(new Value.Bool(false));

        Optional<CellAddress> ref = CellAddress.tryParse(name);
        if (ref.isPresent()) {
            if (match(Type.COLON)) {
                Token end = next();
                Optional<CellAddress> to = end.type() == Type.IDENT ? CellAddress.tryParse(end.text()) : Optional.empty();
                if (to.isEmpty()) {
                    throw new FormulaException(ErrorCode.PARSE,
                            "Expected a cell after ':' at column " + Lexer.column(end.start()));
                }
                return new Expr.Range(ref.get(), to.get());
            }
            return new Expr.Ref(ref.get());
        }
        throw new FormulaException(ErrorCode.NAME, "Unknown name '" + name + "'");
    }

    private static BinaryOp binaryOp(Type type) {
        return switch (type) {
            case PLUS -> BinaryOp.ADD;
            case MINUS -> BinaryOp.SUB;
            case STAR -> BinaryOp.MUL;
            case SLASH -> BinaryOp.DIV;
            case CARET -> BinaryOp.POW;
            case AMP -> BinaryOp.CONCAT;
            case EQ -> BinaryOp.EQ;
            case NEQ -> BinaryOp.NEQ;
            case LT -> BinaryOp.LT;
            case LTE -> BinaryOp.LTE;
            case GT -> BinaryOp.GT;
            case GTE -> BinaryOp.GTE;
            default -> null;
        };
    }

    private Token peek() {
        return tokens.get(index);
    }

    private Token next() {
        Token token = tokens.get(index);
        if (token.type() != Type.EOF) index++;
        return token;
    }

    private boolean match(Type type) {
        if (peek().type() != type) return false;
        next();
        return true;
    }

    private void expect(Type type, String message) {
        if (!match(type)) throw new FormulaException(ErrorCode.PARSE, message);
    }

    private FormulaException unexpected(Token token) {
        if (token.type() == Type.EOF) return new FormulaException(ErrorCode.PARSE, "The formula ends too early");
        return new FormulaException(ErrorCode.PARSE,
                "Unexpected '" + token.text() + "' at column " + Lexer.column(token.start()));
    }
}
