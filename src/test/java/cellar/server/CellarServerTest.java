package cellar.server;

import cellar.engine.Sheet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CellarServerTest {

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private Sheet sheet;
    private CellarServer server;

    @BeforeEach
    void start() throws Exception {
        sheet = new Sheet();
        sheet.load(SheetStore.sample());
        server = new CellarServer(sheet, new SheetStore(null), "127.0.0.1", 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.port() + path);
    }

    @Test
    void servesTheSheet() throws Exception {
        HttpResponse<String> res = get("/api/sheet");
        assertEquals(200, res.statusCode());
        Map<?, ?> body = (Map<?, ?>) Json.parse(res.body());
        assertEquals(26.0, body.get("cols"));
        assertEquals(sheet.snapshot().cells().size(), ((List<?>) body.get("cells")).size());
    }

    @Test
    void editsComeBackInWaveOrder() throws Exception {
        HttpResponse<String> res = post("/api/cells", "{\"edits\":[{\"ref\":\"J7\",\"raw\":\"300\"}]}");
        assertEquals(200, res.statusCode());
        List<?> cells = (List<?>) ((Map<?, ?>) Json.parse(res.body())).get("cells");
        List<String> order = cells.stream().map(c -> String.valueOf(((Map<?, ?>) c).get("ref"))).toList();
        assertEquals(List.of("J7", "E16", "B19"), order);
        assertEquals("Up 2754 this week", sheet.value("B19").display());
    }

    @Test
    void pastedFormulasShift() throws Exception {
        post("/api/cells", "{\"edits\":[{\"ref\":\"C20\",\"raw\":\"=B4*$J$4\",\"from\":\"C4\"}]}");
        assertEquals("=B20*$J$4", sheet.rawAt(cellar.core.CellAddress.parse("C20")));
    }

    @Test
    void undoRedoAndReset() throws Exception {
        post("/api/cells", "{\"edits\":[{\"ref\":\"A1\",\"raw\":\"Changed\"}]}");
        post("/api/undo", "{}");
        assertEquals("Coffee cart — week 48", sheet.value("A1").display());
        post("/api/redo", "{}");
        assertEquals("Changed", sheet.value("A1").display());
        post("/api/reset", "{}");
        assertEquals("Coffee cart — week 48", sheet.value("A1").display());
    }

    @Test
    void rejectsBadAndCrossSiteWrites() throws Exception {
        assertEquals(400, post("/api/cells", "{\"edits\":[{\"ref\":\"nope\"}]}").statusCode());
        assertEquals(400, post("/api/cells", "{\"edits\":[{\"ref\":\"AA1\",\"raw\":\"1\"}]}").statusCode());
        assertEquals(400, post("/api/cells", "not json").statusCode());

        HttpResponse<String> plain = http.send(HttpRequest.newBuilder(uri("/api/undo"))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(415, plain.statusCode());

        HttpResponse<String> foreign = http.send(HttpRequest.newBuilder(uri("/api/undo"))
                .header("Content-Type", "application/json")
                .header("Origin", "https://example.com")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, foreign.statusCode());
    }

    @Test
    void servesStaticFilesSafely() throws Exception {
        HttpResponse<String> index = get("/");
        assertEquals(200, index.statusCode());
        assertTrue(index.body().contains("<title>Cellar</title>"));
        assertTrue(index.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'self'"));
        assertEquals("text/javascript; charset=utf-8", get("/app.js").headers().firstValue("Content-Type").orElse(""));
        assertEquals(404, get("/samples/coffee-cart.json").statusCode());
        assertEquals(404, get("/%2e%2e/pom.xml").statusCode());
    }

    @Test
    void exportsCsvWithoutLiveFormulas() throws Exception {
        post("/api/cells", "{\"edits\":[{\"ref\":\"K1\",\"raw\":\"'=HYPERLINK(1)\"},{\"ref\":\"K2\",\"raw\":\"a,b\"}]}");
        String csv = get("/api/export.csv").body();
        assertTrue(csv.startsWith("Coffee cart — week 48,"));
        assertTrue(csv.contains(",'=HYPERLINK(1)"), "text that looks like a formula is defused");
        assertTrue(csv.contains(",\"a,b\""));
    }

    @Test
    void streamsChangesToOtherTabs() throws Exception {
        HttpResponse<InputStream> stream = http.send(HttpRequest.newBuilder(uri("/api/events")).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream.body(), StandardCharsets.UTF_8))) {
            assertEquals("retry: 1500", reader.readLine());
            assertEquals("event: hello", reader.readLine());
            post("/api/cells", "{\"edits\":[{\"ref\":\"B4\",\"raw\":\"113\"}]}");
            String line;
            boolean sawChange = false;
            while ((line = reader.readLine()) != null) {
                if (line.equals("event: change")) {
                    String data = reader.readLine();
                    assertTrue(data.startsWith("data: {\"version\""), data);
                    assertTrue(data.contains("\"ref\":\"B4\""), data);
                    sawChange = true;
                    break;
                }
            }
            assertTrue(sawChange);
        }
    }
}
