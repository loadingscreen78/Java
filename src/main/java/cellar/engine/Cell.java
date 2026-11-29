package cellar.engine;

import cellar.core.CellAddress;
import cellar.core.ErrorCode;
import cellar.core.Value;
import cellar.formula.Expr;
import cellar.formula.FormulaException;
import cellar.formula.Literals;
import cellar.formula.Parser;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What the user typed, what it means, and what it currently evaluates to. Everything except the
 * value is fixed when the cell is written.
 */
final class Cell {

    final CellAddress address;
    final String raw;
    /** Null for constants and for formulas that failed to parse. */
    final Expr formula;
    /** The value of a constant, or the static error of a broken formula. */
    final Value fixed;
    /** Ref and Range nodes in source order: what the UI draws as coloured boxes. */
    final List<Expr> references;
    /** The expanded set of cells this one reads. */
    final Set<CellAddress> precedents;

    Value value = Value.EMPTY;

    private Cell(CellAddress address, String raw, Expr formula, Value fixed,
                 List<Expr> references, Set<CellAddress> precedents) {
        this.address = address;
        this.raw = raw;
        this.formula = formula;
        this.fixed = fixed;
        this.references = references;
        this.precedents = precedents;
    }

    boolean isFormula() {
        return raw.startsWith("=");
    }

    static Cell of(CellAddress address, String raw, Predicate<CellAddress> onSheet) {
        if (!raw.startsWith("=")) {
            return new Cell(address, raw, null, Literals.parse(raw), List.of(), Set.of());
        }
        Expr expr;
        try {
            expr = Parser.parse(raw.substring(1));
        } catch (FormulaException e) {
            return new Cell(address, raw, null, e.toError(), List.of(), Set.of());
        }
        List<Expr> references = expr.references();
        Set<CellAddress> precedents = new LinkedHashSet<>();
        Value.Err offSheet = null;
        for (Expr ref : references) {
            switch (ref) {
                case Expr.Ref r -> {
                    if (onSheet.test(r.address())) precedents.add(r.address());
                    else offSheet = outside(r.toString());
                }
                case Expr.Range r -> {
                    // check the far corner before expanding, so A1:ZZZ9999999 is never materialised
                    if (onSheet.test(r.to())) precedents.addAll(r.cells());
                    else offSheet = outside(r.toString());
                }
                default -> { }
            }
        }
        if (offSheet != null) return new Cell(address, raw, null, offSheet, references, precedents);
        return new Cell(address, raw, expr, null, references, precedents);
    }

    private static Value.Err outside(String ref) {
        return new Value.Err(ErrorCode.REF, ref + " is outside the sheet");
    }
}
