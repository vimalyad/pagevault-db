import com.versiondb.tools.VersionDb;
import com.versiondb.query.Optimizer;
import com.versiondb.query.Parser;
import com.versiondb.query.plan.IndexScanPlan;
import com.versiondb.query.plan.SeqScanPlan;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.Random;
import java.util.Arrays;
import java.util.Locale;

/** Identical seeded queries in explicit read transactions, not autocommit. */
class Point {
    public static void main(String[] args) throws Exception {
        int n = 20_000;
        var dir = Files.createTempDirectory("point");
        try (var db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE events (id INT, payload INT)");
            var tx = db.begin();
            for (int i = 0; i < n; i++) {
                db.execute("INSERT INTO events VALUES (" + i + "," + i * 7 + ")", tx);
            }
            db.commit(tx);
            db.execute("CREATE INDEX by_id ON events (id)");
            var optimizer = new Optimizer(db.catalog());
            var sql = Parser.parse("SELECT * FROM events WHERE id = 1");
            if (!(optimizer.optimize(sql) instanceof SeqScanPlan)) throw new AssertionError();
            measure(db, n, 1000, "before");
            long start = System.nanoTime();
            var stats = db.analyze("events");
            System.out.println(stats + " analyze_ms=" + (System.nanoTime() - start) / 1e6);
            if (!(optimizer.optimize(sql) instanceof IndexScanPlan)) throw new AssertionError();
            measure(db, n, 1000, "after");
            measure(db, n, 100_000, "sustained");
        } finally {
            try (var files = Files.walk(dir)) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    static void measure(VersionDb db, int rows, int count, String label) {
        var rng = new Random(42);
        long[] times = new long[count];
        var tx = db.begin();
        for (int i = -100; i < count; i++) {
            int id = rng.nextInt(rows);
            String q = "SELECT * FROM events WHERE id = " + id;
            long start = System.nanoTime();
            var result = db.execute(q, tx).rows();
            if (i >= 0) times[i] = System.nanoTime() - start;
            if (result.size() != 1 || result.get(0).get(0).asInt() != id
                    || result.get(0).get(1).asInt() != id * 7) throw new AssertionError();
        }
        db.commit(tx);
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "%s rows=%d lookups=%d p50_us=%.2f p95_us=%.2f%n",
                label, rows, count, times[count / 2 - 1] / 1e3, times[count * 95 / 100 - 1] / 1e3);
    }
}
