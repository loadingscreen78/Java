package cellar;

import cellar.core.CellAddress;
import cellar.engine.Sheet;
import cellar.server.CellarServer;
import cellar.server.SheetStore;

import java.awt.Desktop;
import java.net.BindException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/** {@code java -jar cellar.jar [--port 7070] [--host 127.0.0.1] [--data file.json | --memory] [--open]} */
public final class App {

    public static final String VERSION = "1.0.0";

    record Options(String host, int port, Path data, boolean open, boolean help) {

        static final String USAGE = """
                Usage: java -jar cellar.jar [options]

                  --port <n>      Port to listen on (default 7070, or $PORT)
                  --host <addr>   Address to bind (default 127.0.0.1)
                  --data <file>   Where the sheet is saved (default cellar-data/sheet.json)
                  --memory        Keep the sheet in memory only
                  --open          Open the browser once the server is up
                  --help          Show this help
                """;

        static Options parse(String[] args) {
            String host = "127.0.0.1";
            int port = Optional.ofNullable(System.getenv("PORT")).map(Integer::parseInt).orElse(7070);
            Path data = Path.of("cellar-data", "sheet.json");
            boolean open = false;
            boolean help = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--port" -> port = parsePort(value(args, ++i, "--port"));
                    case "--host" -> host = value(args, ++i, "--host");
                    case "--data" -> data = Path.of(value(args, ++i, "--data"));
                    case "--memory" -> data = null;
                    case "--open" -> open = true;
                    case "--help", "-h" -> help = true;
                    default -> throw new IllegalArgumentException("Unknown option " + args[i]);
                }
            }
            return new Options(host, port, data, open, help);
        }

        private static String value(String[] args, int i, String flag) {
            if (i >= args.length) throw new IllegalArgumentException(flag + " needs a value");
            return args[i];
        }

        private static int parsePort(String text) {
            try {
                int port = Integer.parseInt(text);
                if (port < 0 || port > 65535) throw new NumberFormatException();
                return port;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Not a port: " + text);
            }
        }
    }

    private App() {}

    public static void main(String[] args) throws Exception {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("cellar: " + e.getMessage());
            System.err.print(Options.USAGE);
            System.exit(2);
            return;
        }
        if (options.help()) {
            System.out.print(Options.USAGE);
            return;
        }

        SheetStore store = new SheetStore(options.data());
        Sheet sheet = new Sheet();
        Optional<Map<CellAddress, String>> saved = store.load();
        sheet.load(saved.orElseGet(SheetStore::sample));

        CellarServer server = new CellarServer(sheet, store, options.host(), options.port());
        try {
            server.start();
        } catch (BindException e) {
            System.err.println("cellar: port " + options.port() + " is already in use. Try --port 7071.");
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            store.flush(sheet);
        }, "cellar-shutdown"));

        String where = options.data() == null ? "memory only"
                : options.data() + (saved.isPresent() ? "" : "  (new file, starting from the sample sheet)");
        System.out.printf("""

                  Cellar %s - a spreadsheet engine in plain Java

                  open   %s
                  data   %s

                  Ctrl+C to stop.

                """, VERSION, server.url(), where);

        if (options.open() && Desktop.isDesktopSupported()) {
            try {
                Desktop.getDesktop().browse(URI.create(server.url()));
            } catch (Exception e) {
                System.err.println("cellar: could not open a browser: " + e.getMessage());
            }
        }
    }
}
