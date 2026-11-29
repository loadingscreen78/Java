package cellar.engine;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SheetTest {

    private final Sheet sheet = new Sheet();

    private String show(String ref) {
        return sheet.value(ref).display();
    }

    @Test
    void literalsAreInterpreted() {
        sheet.set("A1", "1,240.5");
        sheet.set("A2", "12%");
        sheet.set("A3", "true");
        sheet.set("A4", "'0042");
        sheet.set("A5", "hello");
        assertEquals(new Value.Num(1240.5), sheet.value("A1"));
        assertEquals(new Value.Num(0.12), sheet.value("A2"));
        assertEquals(new Value.Bool(true), sheet.value("A3"));
        assertEquals(new Value.Text("0042"), sheet.value("A4"));
        assertEquals(new Value.Text("hello"), sheet.value("A5"));
    }

    @Test
    void changesPropagateDownstream() {
        sheet.set("A1", "2");
        sheet.set("B1", "=A1*10");
        sheet.set("C1", "=B1+A1");
        Recalc r = sheet.set("A1", "3");
        assertEquals("33", show("C1"));
        assertEquals(List.of("A1", "B1", "C1"), refs(r));
        assertEquals(List.of(0, 1, 2), r.cells().stream().map(CellView::depth).toList());
        assertEquals(3, r.levels());
    }

    @Test
    void onlyAffectedCellsAreRecalculated() {
        sheet.set("A1", "1");
        sheet.set("B1", "=A1+1");
        sheet.set("A2", "5");
        sheet.set("B2", "=A2+1");
        assertEquals(List.of("A2", "B2"), refs(sheet.set("A2", "6")));
    }

    @Test
    void diamondDependenciesEvaluateOnceInOrder() {
        sheet.set("A1", "1");
        sheet.set("B1", "=A1+1");
        sheet.set("B2", "=A1*2");
        sheet.set("C1", "=B1+B2");
        Recalc r = sheet.set("A1", "10");
        assertEquals("31", show("C1"));
        assertEquals(4, r.cells().size());
        assertEquals(2, r.cells().getLast().depth());
    }

    @Test
    void blankReferencesReadAsZero() {
        sheet.set("B1", "=A1");
        assertEquals("0", show("B1"));
        sheet.set("A1", "7");
        assertEquals("7", show("B1"));
        sheet.set("A1", "");
        assertEquals("0", show("B1"));
    }

    @Test
    void cyclesAreDetectedNamedAndRecoverable() {
        sheet.set("A1", "=B1+1");
        sheet.set("B1", "=C1+1");
        sheet.set("C1", "=A1+1");
        sheet.set("D1", "=A1*2");
        for (String ref : List.of("A1", "B1", "C1")) {
            assertEquals(ErrorCode.CYCLE, error(ref), ref);
        }
        assertEquals("Circular reference: A1 → B1 → C1 → A1", message("A1"));
        assertEquals(ErrorCode.CYCLE, error("D1"), "cells downstream of a cycle inherit its error");

        sheet.set("C1", "1");
        assertEquals("3", show("A1"));
        assertEquals("6", show("D1"));
    }

    @Test
    void selfReferenceIsACycle() {
        sheet.set("A1", "=A1+1");
        assertEquals("Circular reference: A1 → A1", message("A1"));
    }

    @Test
    void rangesCanCloseACycle() {
        sheet.set("A1", "1");
        sheet.set("A3", "=SUM(A1:A3)");
        assertEquals(ErrorCode.CYCLE, error("A3"));
    }

    @Test
    void errorsPropagateWithTheirReason() {
        sheet.set("A1", "0");
        sheet.set("B1", "=10/A1");
        sheet.set("C1", "=B1+1");
        assertEquals(ErrorCode.DIV_ZERO, error("C1"));
        assertEquals("Division by zero", message("C1"));
        sheet.set("A1", "4");
        assertEquals("3.5", show("C1"));
    }

    @Test
    void referencesOffTheSheetAreRefErrors() {
        sheet.set("A1", "=Z101");
        assertEquals(ErrorCode.REF, error("A1"));
        sheet.set("A2", "=SUM(A1:ZZZ9999999)");
        assertEquals(ErrorCode.REF, error("A2"), "huge ranges are rejected before they are expanded");
        assertThrows(IllegalArgumentException.class, () -> sheet.set("AA1", "1"));
    }

    @Test
    void undoAndRedoRestoreWholeActions() {
        sheet.set("A1", "1");
        sheet.set("B1", "=A1*2");
        sheet.apply(List.of(Edit.of("A1", "5"), Edit.of("A2", "x")));
        assertEquals("10", show("B1"));

        Recalc undone = sheet.undo();
        assertEquals("2", show("B1"));
        assertEquals("", sheet.rawAt(CellAddress.parse("A2")));
        assertTrue(undone.canRedo());

        sheet.redo();
        assertEquals("10", show("B1"));
        assertEquals("x", show("A2"));

        sheet.undo();
        sheet.set("C1", "new");
        assertFalse(sheet.redo().canRedo(), "a new edit discards the redo stack");
        assertEquals("2", show("B1"));
    }

    @Test
    void noOpEditsDoNotTouchHistory() {
        sheet.set("A1", "1");
        Recalc same = sheet.set("A1", "1");
        assertTrue(same.isEmpty());
        sheet.undo();
        assertFalse(sheet.undo().canUndo());
    }

    @Test
    void replaceAllIsOneUndoableStep() {
        sheet.set("A1", "mine");
        sheet.set("B2", "=A1");
        sheet.replaceAll(Map.of(CellAddress.parse("C3"), "theirs"));
        assertEquals(1, sheet.snapshot().cells().size());
        sheet.undo();
        assertEquals("mine", show("A1"));
        assertEquals("mine", show("B2"));
        assertEquals("", sheet.rawAt(CellAddress.parse("C3")));
    }

    @Test
    void longChainsDoNotOverflowTheStack() {
        Sheet tall = new Sheet(1, 20_000);
        List<Edit> edits = new ArrayList<>();
        edits.add(Edit.of("A1", "1"));
        for (int r = 2; r <= 20_000; r++) edits.add(Edit.of("A" + r, "=A" + (r - 1) + "+1"));
        tall.apply(edits);
        assertEquals("20000", tall.value("A20000").display());

        Recalc r = tall.set("A1", "0");
        assertEquals("19999", tall.value("A20000").display());
        assertEquals(20_000, r.levels());
    }

    @Test
    void snapshotsListFormulaReferences() {
        sheet.set("C1", "=SUM(A1:B2) + $D$4 + A1");
        CellView view = sheet.snapshot().cells().getFirst();
        assertEquals(List.of("A1:B2", "D4", "A1"), view.refs());
    }

    private ErrorCode error(String ref) {
        return assertInstanceOf(Value.Err.class, sheet.value(ref), ref).code();
    }

    private String message(String ref) {
        return assertInstanceOf(Value.Err.class, sheet.value(ref), ref).message();
    }

    private static List<String> refs(Recalc r) {
        return r.cells().stream().map(c -> c.address().toString()).toList();
    }
}
