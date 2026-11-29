package cellar.formula;

import cellar.core.ErrorCode;
import cellar.core.Value;

/**
 * Raised while parsing or evaluating a formula. It carries the error value the cell should show.
 * Stack traces are disabled: these are expected, frequent, and never debugged from a trace.
 */
public final class FormulaException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Value.Err error;

    public FormulaException(ErrorCode code, String message) {
        this(new Value.Err(code, message));
    }

    public FormulaException(Value.Err error) {
        super(error.message(), null, false, false);
        this.error = error;
    }

    public ErrorCode code() {
        return error.code();
    }

    public Value.Err toError() {
        return error;
    }
}
