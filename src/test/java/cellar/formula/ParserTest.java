package cellar.formula;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParserTest {

    private static Value eval(String formula) {
        return eval(formula, Map.of());
    }

    private static Value eval(String formula, Map<String, Value> cells) {
        Evaluator evaluator = new Evaluator(a -> cells.getOrDefault(a.toString(), Value.EMPTY));
        return evaluator.evaluate(Parser.parse(formula));
    }

    private static double number(String formula) {
        return assertInstanceOf(Value.Num.class, eval(formula), formula).value();
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', value = {
            "1+2*3       | 7",
            "(1+2)*3     | 9",
            "2^3^2       | 512",
            "-2^2        | -4",
            "(-2)^2      | 4",
            "2^-1        | 0.5",
            "10-4-3      | 3",
            "12/4/3      | 1",
            "50%         | 0.5",
            "200*15%     | 30",
            "--3         | 3",
            "1e3+.5      | 1000.5",
    })
    void respectsPrecedenceAndAssociativity(String formula, double expected) {
        assertEquals(expected, number(formula), 1e-12);
    }

    @Test
    void comparisonsBindLooserThanConcatenation() {
        assertEquals(new Value.Bool(true), eval("\"ab\"=\"a\"&\"b\""));
        assertEquals(new Value.Bool(true), eval("1+1=2"));
        assertEquals(new Value.Bool(true), eval("\"apple\"<\"Banana\""), "text compares without case");
        assertEquals(new Value.Bool(true), eval("0.1+0.2=0.3"), "float noise is tolerated");
        assertEquals(new Value.Bool(true), eval("1<>2"));
    }

    @Test
    void stringsUseDoubledQuotesAsEscapes() {
        assertEquals(new Value.Text("say \"hi\""), eval("\"say \"\"hi\"\"\""));
    }

    @Test
    void referencesAndRangesAreCollectedInOrder() {
        Expr expr = Parser.parse("SUM(B2:C3, $A$1) + D4");
        List<String> refs = expr.references().stream().map(Expr::toString).toList();
        assertEquals(List.of("B2:C3", "A1", "D4"), refs);
    }

    @Test
    void rangesAreNormalised() {
        Expr.Range range = assertInstanceOf(Expr.Range.class, ((Expr.Call) Parser.parse("SUM(C3:A1)")).args().getFirst());
        assertEquals(CellAddress.parse("A1"), range.from());
        assertEquals(CellAddress.parse("C3"), range.to());
        assertEquals(9, range.cells().size());
    }

    @Test
    void cellValuesFlowIn() {
        Map<String, Value> cells = Map.of("A1", new Value.Num(4), "A2", new Value.Text("3"));
        assertEquals(new Value.Num(7), eval("A1+A2", cells), "numeric text is coerced");
        assertEquals(new Value.Num(4), eval("A1+B9", cells), "blank cells count as zero");
    }

    @Test
    void reportsUsefulParseErrors() {
        assertError(ErrorCode.PARSE, "The formula ends too early", "1+");
        assertError(ErrorCode.PARSE, "A ')' is missing", "(1+2");
        assertError(ErrorCode.PARSE, "Unexpected ')' at column 4", "1+)");
        assertError(ErrorCode.NAME, "There is no function called NOPE", "NOPE(1)");
        assertError(ErrorCode.NAME, "Unknown name 'hello'", "hello");
        assertError(ErrorCode.PARSE, "ROUND takes 1 to 2 arguments, but got 3", "ROUND(1,2,3)");
        assertError(ErrorCode.PARSE, "IF takes 2 to 3 arguments, but got 1", "IF(TRUE)");
        assertTrue(assertThrows(FormulaException.class, () -> Parser.parse("\"open")).getMessage().contains("closing quote"));
    }

    @Test
    void refusesPathologicalNesting() {
        String deep = "(".repeat(500) + "1" + ")".repeat(500);
        assertEquals(ErrorCode.PARSE, assertThrows(FormulaException.class, () -> Parser.parse(deep)).code());
    }

    @Test
    void errorLiteralsParse() {
        Value v = eval("#REF!");
        assertEquals(ErrorCode.REF, assertInstanceOf(Value.Err.class, v).code());
    }

    @Test
    void arithmeticErrorsBecomeValues() {
        assertEquals(ErrorCode.DIV_ZERO, ((Value.Err) eval("1/0")).code());
        assertEquals(ErrorCode.VALUE, ((Value.Err) eval("\"abc\"*2")).code());
        assertEquals(ErrorCode.NUM, ((Value.Err) eval("10^999")).code());
        assertEquals(ErrorCode.VALUE, ((Value.Err) eval("A1:A3")).code(), "a bare range is not a value");
    }

    private static void assertError(ErrorCode code, String message, String formula) {
        FormulaException e = assertThrows(FormulaException.class, () -> Parser.parse(formula), formula);
        assertEquals(code, e.code(), formula);
        assertEquals(message, e.getMessage(), formula);
    }
}
