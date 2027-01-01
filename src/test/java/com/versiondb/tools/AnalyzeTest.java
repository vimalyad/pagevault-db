package com.versiondb.tools;

import com.versiondb.query.Optimizer;
import com.versiondb.query.Parser;
import com.versiondb.query.plan.IndexScanPlan;
import com.versiondb.shared.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AnalyzeTest {
    @TempDir Path dir;

    @Test void countsVisibleRowsAndDistinctNonNullKeys() {
        try (var db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE t (id INT, k INT)");
            db.execute("CREATE INDEX by_k ON t (k)");
            assertEquals(0, db.analyze("t").numTuples());
            db.execute("INSERT INTO t VALUES (1, 5)");
            db.execute("INSERT INTO t VALUES (2, 5)");
            db.execute("INSERT INTO t VALUES (3, NULL)");
            var pending = db.begin();
            db.execute("INSERT INTO t VALUES (4, 6)", pending);
            var stats = db.analyze("t");
            assertEquals(3, stats.numTuples());
            assertEquals(1, stats.columnStats().get("k").nullCount());
            assertEquals(1, stats.columnStats().get("k").numDistinct());
            assertFalse(stats.columnStats().containsKey("id"));
            db.commit(pending);
            assertEquals(2, db.analyze("t").columnStats().get("k").numDistinct());
            assertThrows(StorageException.class, () -> db.analyze("unknown"));
        }
    }

    @Test void selectsTheIndexAndPreservesQueryResults() {
        try (var db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE t (id INT, payload INT)");
            var tx = db.begin();
            for (int i = 0; i < 6000; i++) {
                db.execute("INSERT INTO t VALUES (" + i + ", " + i * 2 + ")", tx);
            }
            db.commit(tx);
            db.execute("CREATE INDEX by_id ON t (id)");
            String sql = "SELECT * FROM t WHERE id = 159";
            var expected = db.execute(sql).rows();
            db.analyze("t");
            assertInstanceOf(IndexScanPlan.class, new Optimizer(db.catalog()).optimize(Parser.parse(sql)));
            assertEquals(expected, db.execute(sql).rows());
        }
    }
}
