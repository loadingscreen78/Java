package cellar.server;

import cellar.core.CellAddress;
import cellar.core.Value;
import cellar.engine.CellView;
import cellar.engine.Edit;
import cellar.engine.Recalc;
import cellar.engine.Sheet;
import cellar.engine.Snapshot;
import cellar.formula.References;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The HTTP side: a JSON API, a server-sent event stream that keeps every open tab in step, and
 * the static front end. Built on the JDK's own {@code com.sun.net.httpserver} with one virtual
 * thread per request, so long-lived event streams cost almost nothing.
 */
public final class CellarServer {

    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final long HEARTBEAT_SECONDS = 15;

    private final Sheet sheet;
    private final SheetStore store;
    private final EventHub hub = new EventHub();
    private final String host;
    private final int port;
    private final boolean loopbackOnly;
    private final List<HttpServer> listeners = new ArrayList<>();
    private ExecutorService executor;

    public CellarServer(Sheet sheet, SheetStore store, String host, int port) throws IOException {
        this.sheet = sheet;
        this.store = store;
        this.host = host;
        this.port = port;
        this.loopbackOnly = InetAddress.getByName(host).isLoopbackAddress();
    }

    public void start() throws IOException {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        StaticFiles statics = new StaticFiles("/web");
        HttpServer primary = listen(new InetSocketAddress(host, port), statics);
        listeners.add(primary);
        if (host.equals("127.0.0.1")) {
            // Many clients try ::1 first for "localhost"; answer there too instead of making them time out.
            try {
                listeners.add(listen(new InetSocketAddress("::1", primary.getAddress().getPort()), statics));
            } catch (IOException noIpv6) {
                // IPv6 loopback unavailable: IPv4 alone is fine
            }
        }
        listeners.forEach(HttpServer::start);
    }

    private HttpServer listen(InetSocketAddress address, StaticFiles statics) throws IOException {
        HttpServer server = HttpServer.create(address, 64);
        server.setExecutor(executor);
        server.createContext("/api/", this::api);
        server.createContext("/", statics);
        return server;
    }

    public void stop() {
        listeners.forEach(server -> server.stop(0));
        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public int port() {
        return listeners.getFirst().getAddress().getPort();
    }

    public String url() {
        String shown = host.equals("0.0.0.0") || host.equals("127.0.0.1") ? "localhost"
                : host.contains(":") ? "[" + host + "]" : host;
        return "http://" + shown + ":" + port();
    }

    // ---- routing ------------------------------------------------------------------------------

    private void api(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            try {
                if (!hostAllowed(ex)) {
                    json(ex, 403, Map.of("error", "This server only answers to localhost"));
                    return;
                }
                if (method.equals("POST") && !postAllowed(ex)) return;
                switch (method + " " + path) {
                    case "GET /api/sheet" -> json(ex, 200, snapshot());
                    case "GET /api/functions" -> json(ex, 200, Payloads.functions());
                    case "GET /api/export.csv" -> csv(ex);
                    case "GET /api/events" -> events(ex);
                    case "POST /api/cells" -> changed(ex, sheet.apply(edits(readBody(ex))));
                    case "POST /api/undo" -> changed(ex, sheet.undo());
                    case "POST /api/redo" -> changed(ex, sheet.redo());
                    case "POST /api/reset" -> changed(ex, sheet.replaceAll(SheetStore.sample()));
                    default -> json(ex, 404, Map.of("error", "No such endpoint: " + method + " " + path));
                }
            } catch (IllegalArgumentException e) {
                json(ex, 400, Map.of("error", e.getMessage()));
            } catch (IOException e) {
                throw e;
            } catch (RuntimeException e) {
                System.err.println("cellar: " + method + " " + path + " failed: " + e);
                json(ex, 500, Map.of("error", "Internal error"));
            }
        }
    }

    private Map<String, Object> snapshot() {
        Snapshot snapshot = sheet.snapshot();
        String file = store.file().map(p -> p.getFileName().toString()).orElse("in memory");
        return Payloads.snapshot(snapshot, file, hub.size());
    }

    private void changed(HttpExchange ex, Recalc recalc) throws IOException {
        String origin = ex.getRequestHeaders().getFirst("X-Cellar-Client");
        Map<String, Object> payload = Payloads.recalc(recalc, origin);
        if (!recalc.isEmpty()) {
            store.scheduleSave(sheet);
            hub.publish("change", Json.write(payload));
        }
        json(ex, 200, payload);
    }

    /** Reads {@code {"edits":[{"ref":"B4","raw":"=A4*2","from":"B3"}]}}. {@code from} shifts the formula. */
    private List<Edit> edits(String body) {
        if (!(Json.parse(body) instanceof Map<?, ?> root) || !(root.get("edits") instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected {\"edits\": [...]}");
        }
        if (list.size() > sheet.cols() * sheet.rows()) throw new IllegalArgumentException("Too many edits");
        List<Edit> edits = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> edit) || !(edit.get("ref") instanceof String ref)) {
                throw new IllegalArgumentException("Each edit needs a \"ref\"");
            }
            CellAddress target = CellAddress.parse(ref);
            String raw = edit.get("raw") instanceof String s ? s : "";
            if (edit.get("from") instanceof String from) {
                CellAddress source = CellAddress.parse(from);
                raw = References.shift(raw, target.col() - source.col(), target.row() - source.row(),
                        sheet.cols(), sheet.rows());
            }
            edits.add(new Edit(target, raw));
        }
        return edits;
    }

    // ---- server-sent events -------------------------------------------------------------------

    private void events(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream out = ex.getResponseBody();
        try (EventHub.Subscriber subscriber = hub.subscribe()) {
            send(out, "retry: 1500\nevent: hello\ndata: {\"version\":" + sheet.version() + "}\n\n");
            while (!subscriber.dropped()) {
                String frame = subscriber.poll(HEARTBEAT_SECONDS, TimeUnit.SECONDS);
                send(out, frame != null ? frame : ": keep-alive\n\n");
            }
        } catch (IOException | InterruptedException e) {
            // the tab went away, or the server is stopping
        }
    }

    private static void send(OutputStream out, String frame) throws IOException {
        out.write(frame.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ---- CSV export ---------------------------------------------------------------------------

    private void csv(HttpExchange ex) throws IOException {
        Snapshot s = sheet.snapshot();
        int maxRow = -1;
        int maxCol = -1;
        for (CellView c : s.cells()) {
            maxRow = Math.max(maxRow, c.address().row());
            maxCol = Math.max(maxCol, c.address().col());
        }
        String[][] grid = new String[maxRow + 1][maxCol + 1];
        for (CellView c : s.cells()) grid[c.address().row()][c.address().col()] = csvField(c.value());
        StringBuilder sb = new StringBuilder();
        for (String[] row : grid) {
            for (int col = 0; col < row.length; col++) {
                if (col > 0) sb.append(',');
                if (row[col] != null) sb.append(row[col]);
            }
            sb.append("\r\n");
        }
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/csv; charset=utf-8");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"cellar.csv\"");
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    /** Quotes when needed, and defuses text that a spreadsheet would run as a formula on import. */
    private static String csvField(Value value) {
        String text = value.display();
        if (value instanceof Value.Text && !text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            text = "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    // ---- request hygiene ----------------------------------------------------------------------

    /** Guards against DNS rebinding: a loopback server only answers requests addressed to loopback. */
    private boolean hostAllowed(HttpExchange ex) {
        if (!loopbackOnly) return true;
        String header = ex.getRequestHeaders().getFirst("Host");
        if (header == null) return false;
        String name = header.startsWith("[") ? header.substring(0, header.indexOf(']') + 1)
                : header.contains(":") ? header.substring(0, header.lastIndexOf(':')) : header;
        name = name.toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.equals("127.0.0.1") || name.equals("[::1]");
    }

    /** Writes must be JSON from this page's own origin, which shuts out cross-site form posts. */
    private boolean postAllowed(HttpExchange ex) throws IOException {
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            json(ex, 415, Map.of("error", "Send JSON"));
            return false;
        }
        String origin = ex.getRequestHeaders().getFirst("Origin");
        String host = ex.getRequestHeaders().getFirst("Host");
        if (origin != null && !origin.equals("http://" + host)) {
            json(ex, 403, Map.of("error", "Cross-origin writes are not allowed"));
            return false;
        }
        return true;
    }

    private static String readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) throw new IllegalArgumentException("Request body too large");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static void json(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] body = Json.write(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }
}
