package cellar.formula;

import cellar.core.ErrorCode;
import cellar.core.Value;
import cellar.engine.Sheet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Functions exercised through a real sheet, the way users meet them. */
class FunctionsTest {

    private Sheet sheet;

    @BeforeEach
    void table() {
        sheet = new Sheet();
        String[][] rows = {
                {"Fruit", "Qty", "Price"},
                {"apple", "4", "0.5"},
                {"banana", "12", "0.25"},
                {"cherry", "", "8"},
                {"blueberry", "30", "0.1"},
        };
        for (int r = 0; r < rows.length; r++) {
            for (int c = 0; c < rows[r].length; c++) {
                sheet.set(String.valueOf((char) ('A' + c)) + (r + 1), rows[r][c]);
            }
        }
    }

    private Value eval(String formula) {
        sheet.set("Z1", formula);
        return sheet.value("Z1");
    }

    private String show(String formula) {
        return eval(formula).display();
    }

    @Test
    void aggregatesSkipTextAndBlanksInRanges() {
        assertEquals("46", show("=SUM(B1:B5)"));
        assertEquals("15.3333333333", show("=AVERAGE(B1:B5)"));
        assertEquals("3", show("=COUNT(B1:B5)"));
        assertEquals("4", show("=MIN(B2:B5)"));
        assertEquals("30", show("=MAX(B2:B5)"));
        assertEquals("12", show("=MEDIAN(B2:B5)"));
        assertEquals("4", show("=COUNTA(B1:B5)"));
        assertEquals("1440", show("=PRODUCT(B2:B5)"));
    }

    @Test
    void directArgumentsAreCoerced() {
        assertEquals("6", show("=SUM(1, \"2\", TRUE, 2)"));
        assertEquals(ErrorCode.VALUE, error("=SUM(\"two\")"));
    }

    @Test
    void sumKeepsCentsHonest() {
        for (int r = 10; r < 60; r++) sheet.set("A" + r, "0.1");
        assertEquals("5", show("=SUM(A10:A59)"));
    }

    @Test
    void rounding() {
        assertEquals("2.68", show("=ROUND(2.675, 2)"));
        assertEquals("-3", show("=ROUND(-2.5)"));
        assertEquals("1200", show("=ROUND(1234, -2)"));
        assertEquals("-3", show("=INT(-2.5)"));
        assertEquals("1", show("=MOD(-5, 3)"));
        assertEquals(ErrorCode.DIV_ZERO, error("=MOD(1, 0)"));
        assertEquals(ErrorCode.NUM, error("=SQRT(-1)"));
        assertEquals(ErrorCode.DIV_ZERO, error("=AVERAGE(A1:A5)"));
    }

    @Test
    void conditionalAggregates() {
        assertEquals("2", show("=COUNTIF(B2:B5, \">10\")"));
        assertEquals("2", show("=COUNTIF(A2:A5, \"b*\")"));
        assertEquals("1", show("=COUNTIF(B2:B5, \"\")"));
        assertEquals("3", show("=COUNTIF(A2:A5, \"<>banana\")"));
        assertEquals("42", show("=SUMIF(A2:A5, \"b*\", B2:B5)"));
        assertEquals("42", show("=SUMIF(B2:B5, \">=12\")"));
    }

    @Test
    void logic() {
        assertEquals("yes", show("=IF(B3>10, \"yes\", \"no\")"));
        assertEquals("FALSE", show("=IF(FALSE, 1)"));
        assertEquals("ok", show("=IF(TRUE, \"ok\", 1/0)"), "the unused branch is never evaluated");
        assertEquals("TRUE", show("=AND(B2>1, B3>1)"));
        assertEquals("TRUE", show("=OR(B2>100, B3>1)"));
        assertEquals("FALSE", show("=NOT(TRUE)"));
        assertEquals("safe", show("=IFERROR(1/0, \"safe\")"));
        assertEquals("TRUE", show("=ISBLANK(B4)"));
        assertEquals("TRUE", show("=ISERROR(1/0)"));
        assertEquals("TRUE", show("=ISTEXT(A1)"));
        assertEquals("FALSE", show("=ISNUMBER(A1)"));
    }

    @Test
    void text() {
        assertEquals("apple×4", show("=CONCAT(A2, \"×\", B2)"));
        assertEquals("APPLE", show("=UPPER(A2)"));
        assertEquals("6", show("=LEN(A3)"));
        assertEquals("a b c", show("=TRIM(\"  a   b c \")"));
        assertEquals("ban", show("=LEFT(A3, 3)"));
        assertEquals("ry", show("=RIGHT(A4, 2)"));
        assertEquals("ueb", show("=MID(A5, 3, 3)"));
        assertEquals("▌▌▌", show("=REPT(\"▌\", 3)"));
        assertEquals("2.5x", show("=2.5&\"x\""));
        assertEquals(ErrorCode.VALUE, error("=REPT(\"ab\", 100000)"));
    }

    @Test
    void lookups() {
        assertEquals("12", show("=INDEX(B1:B5, 3)"));
        assertEquals("0.25", show("=INDEX(A1:C5, 3, 3)"));
        assertEquals("Qty", show("=INDEX(A1:C1, 2)"), "a single row indexes by column");
        assertEquals("4", show("=MATCH(\"cherry\", A1:A5, 0)"));
        assertEquals("blueberry", show("=INDEX(A1:A5, MATCH(MAX(B2:B5), B1:B5, 0))"));
        assertEquals("8", show("=VLOOKUP(\"CHERRY\", A1:C5, 3, FALSE)"));
        assertEquals(ErrorCode.NA, error("=VLOOKUP(\"kiwi\", A1:C5, 2, FALSE)"));
        assertEquals(ErrorCode.REF, error("=INDEX(B1:B5, 9)"));
        assertEquals(ErrorCode.VALUE, error("=MATCH(1, A1:C5, 0)"));

        sheet.set("E1", "10");
        sheet.set("E2", "20");
        sheet.set("E3", "30");
        sheet.set("F1", "low");
        sheet.set("F2", "mid");
        sheet.set("F3", "high");
        assertEquals("mid", show("=VLOOKUP(25, E1:F3, 2)"), "approximate match finds the last row not above");
        assertEquals("2", show("=MATCH(29, E1:E3)"));
    }

    @Test
    void everyFunctionIsDocumented() {
        assertTrue(Functions.all().size() >= 38);
        for (Functions.Definition fn : Functions.all()) {
            assertTrue(fn.signature().startsWith(fn.name() + "("), fn.name());
            assertTrue(fn.summary().endsWith("."), fn.name());
        }
    }

    private ErrorCode error(String formula) {
        return assertInstanceOf(Value.Err.class, eval(formula), formula).code();
    }
}
