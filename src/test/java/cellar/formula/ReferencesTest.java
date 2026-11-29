package cellar.formula;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReferencesTest {

    private static String shift(String raw, int dCol, int dRow) {
        return References.shift(raw, dCol, dRow, 26, 100);
    }

    @Test
    void movesRelativeReferences() {
        assertEquals("=B5*2", shift("=B4*2", 0, 1));
        assertEquals("=SUM(C1:C9)", shift("=SUM(B1:B9)", 1, 0));
    }

    @Test
    void keepsAnchoredParts() {
        assertEquals("=B5*$J$4", shift("=B4*$J$4", 0, 1));
        assertEquals("=$A3+C$1", shift("=$A1+B$1", 1, 2));
    }

    @Test
    void preservesSpacingStringsAndFunctionNames() {
        assertEquals("=IF( B3 > 0 , \"A1 stays\" , LOG10(2) )", shift("=IF( B2 > 0 , \"A1 stays\" , LOG10(2) )", 0, 1));
    }

    @Test
    void referencesPushedOffTheSheetBreak() {
        assertEquals("=#REF!+1", shift("=A1+1", 0, -1));
        assertEquals("=SUM(#REF!)", shift("=SUM(A1:A5)", -1, 0));
        assertEquals("=Z100", shift("=Y99", 1, 1));
        assertEquals("=#REF!", shift("=Z100", 1, 0));
    }

    @Test
    void leavesNonFormulasAndBrokenFormulasAlone() {
        assertEquals("B4", shift("B4", 1, 1));
        assertEquals("=\"unclosed", shift("=\"unclosed", 1, 1));
    }
}
