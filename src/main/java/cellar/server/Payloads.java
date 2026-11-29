package cellar.server;

import cellar.core.Value;
import cellar.engine.CellView;
import cellar.engine.Recalc;
import cellar.engine.Snapshot;
import cellar.formula.Functions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns engine records into the JSON shapes the browser reads. */
final class Payloads {

    private Payloads() {}

    static Map<String, Object> snapshot(Snapshot s, String file, int clients) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cols", s.cols());
        out.put("rows", s.rows());
        out.put("version", s.version());
        out.put("canUndo", s.canUndo());
        out.put("canRedo", s.canRedo());
        out.put("file", file);
        out.put("clients", clients);
        out.put("cells", s.cells().stream().map(Payloads::cell).toList());
        return out;
    }

    static Map<String, Object> recalc(Recalc r, String origin) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", r.version());
        out.put("canUndo", r.canUndo());
        out.put("canRedo", r.canRedo());
        out.put("micros", Math.round(r.nanos() / 100.0) / 10.0);
        out.put("levels", r.levels());
        out.put("origin", origin);
        out.put("cells", r.cells().stream().map(Payloads::cell).toList());
        return out;
    }

    static Map<String, Object> cell(CellView view) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ref", view.address().toString());
        out.put("raw", view.raw());
        out.put("kind", view.value().kind());
        out.put("display", view.value().display());
        switch (view.value()) {
            case Value.Num n -> out.put("value", n.value());
            case Value.Bool b -> out.put("value", b.value());
            case Value.Err e -> out.put("error", e.message());
            default -> { }
        }
        if (!view.refs().isEmpty()) out.put("refs", view.refs());
        out.put("depth", view.depth());
        return out;
    }

    static List<Map<String, Object>> functions() {
        return Functions.all().stream().map(fn -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", fn.name());
            out.put("category", fn.category().label());
            out.put("signature", fn.signature());
            out.put("summary", fn.summary());
            return out;
        }).toList();
    }
}
