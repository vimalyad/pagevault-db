import com.versiondb.tools.VersionDb;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.Locale;

/** Measure end-to-end open time after an indexed, committed batch. */
class Restart {
    public static void main(String[] args) throws Exception {
        int rows = args.length > 0 ? Integer.parseInt(args[0]) : 1000;
        int repeats = args.length > 1 ? Integer.parseInt(args[1]) : 5;
        if (rows < 1 || repeats < 1) throw new IllegalArgumentException("Expected positive rows and repeats");
        var dir = Files.createTempDirectory("pagevault-restart");
        try {
            try (var db = VersionDb.openWithoutVacuum(dir)) {
                db.execute("CREATE TABLE events (id INT, payload VARCHAR)");
                db.execute("CREATE INDEX by_id ON events (id)");
                var batch = db.begin();
                for (int i = 0; i < rows; ++i) {
                    db.execute("INSERT INTO events VALUES (" + i + ", '" + "a".repeat(100) + "')", batch);
                }
                db.commit(batch);
                db.crash();
            }
            System.out.println("run,rows,wal_bytes,open_ms");
            for (int run = 1; run <= repeats; ++run) {
                long bytes = Files.size(dir.resolve(VersionDb.WAL_FILE));
                long start = System.nanoTime();
                try (var db = VersionDb.openWithoutVacuum(dir)) {
                    long elapsed = System.nanoTime() - start;
                    long count = db.execute("SELECT COUNT(*) FROM events").rows().get(0).get(0).asInt();
                    if (count != rows) throw new AssertionError("Recovered " + count + " of " + rows);
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%.3f%n", run, rows, bytes, elapsed / 1e6);
                }
            }
        } finally {
            try (var files = Files.walk(dir)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
