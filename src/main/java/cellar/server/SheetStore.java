package cellar.server;

import cellar.core.CellAddress;
import cellar.engine.Sheet;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Saves the sheet as a small, diff-friendly JSON file: one cell per line, in reading order.
 * Writes are debounced and atomic (temp file, then rename), so a crash never leaves half a file.
 */
public final class SheetStore {

    private static final String FORMAT = "cellar/1";
    private static final long DEBOUNCE_MILLIS = 250;

    private final Path file;
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cellar-store");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> pending;

    /** A null path keeps everything in memory. */
    public SheetStore(Path file) {
        this.file = file;
    }

    public Optional<Path> file() {
        return Optional.ofNullable(file);
    }

    public Optional<Map<CellAddress, String>> load() throws IOException {
        if (file == null || !Files.exists(file)) return Optional.empty();
        return Optional.of(decode(Files.readString(file, StandardCharsets.UTF_8)));
    }

    public synchronized void scheduleSave(Sheet sheet) {
        if (file == null) return;
        if (pending != null) pending.cancel(false);
        pending = writer.schedule(() -> save(sheet), DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
    }

    public synchronized void flush(Sheet sheet) {
        if (file == null) return;
        if (pending != null) pending.cancel(false);
        pending = null;
        save(sheet);
    }

    private void save(Sheet sheet) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, encode(sheet.raws()), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("cellar: could not save " + file + ": " + e.getMessage());
        }
    }

    // ---- format -------------------------------------------------------------------------------

    static String encode(Map<CellAddress, String> raws) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"format\": ").append(Json.quote(FORMAT)).append(",\n  \"cells\": {");
        boolean first = true;
        for (Map.Entry<CellAddress, String> entry : new TreeMap<>(raws).entrySet()) {
            sb.append(first ? "\n" : ",\n");
            first = false;
            sb.append("    ").append(Json.quote(entry.getKey().toString())).append(": ").append(Json.quote(entry.getValue()));
        }
        sb.append(first ? "}\n}\n" : "\n  }\n}\n");
        return sb.toString();
    }

    static Map<CellAddress, String> decode(String json) {
        if (!(Json.parse(json) instanceof Map<?, ?> root)) throw new IllegalArgumentException("Not a Cellar file");
        if (!(root.get("cells") instanceof Map<?, ?> cells)) throw new IllegalArgumentException("Missing \"cells\"");
        Map<CellAddress, String> out = new TreeMap<>();
        cells.forEach((ref, raw) -> out.put(CellAddress.parse(String.valueOf(ref)), String.valueOf(raw)));
        return out;
    }

    /** The coffee-cart sheet that ships inside the jar. */
    public static Map<CellAddress, String> sample() {
        try (InputStream in = SheetStore.class.getResourceAsStream("/samples/coffee-cart.json")) {
            if (in == null) throw new IllegalStateException("Sample sheet missing from the classpath");
            return decode(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
