package cellar.core;

/** The error values a cell can hold, spelled the way spreadsheet users expect. */
public enum ErrorCode {
    DIV_ZERO("#DIV/0!"),
    VALUE("#VALUE!"),
    REF("#REF!"),
    NAME("#NAME?"),
    NUM("#NUM!"),
    NA("#N/A"),
    CYCLE("#CYCLE!"),
    PARSE("#ERROR!");

    private final String label;

    ErrorCode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static ErrorCode fromLabel(String text) {
        for (ErrorCode code : values()) {
            if (code.label.equalsIgnoreCase(text)) return code;
        }
        return null;
    }
}
