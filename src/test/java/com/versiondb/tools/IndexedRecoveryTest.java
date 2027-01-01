package com.versiondb.tools;

import com.versiondb.query.Optimizer;
import com.versiondb.query.Parser;
import com.versiondb.query.plan.IndexScanPlan;
import com.versiondb.query.plan.SeqScanPlan;
import com.versiondb.shared.ColumnStats;
import com.versiondb.shared.TableStats;
import com.versiondb.shared.Value;
import com.versiondb.txn.Transaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class IndexedRecoveryTest {
    @TempDir Path dir;

    // Drive both plans over the same data. Small fixtures otherwise always use
    // a sequential scan and can pass even if the secondary index is stale.
    private static void comparePlans(VersionDb db, int key, int expected) {
        var catalog = db.catalog();
        int table = catalog.getTable("t").tableId();
        String sql = "SELECT * FROM t WHERE k = " + key;
        var optimizer = new Optimizer(catalog);
        catalog.updateStats(table, new TableStats(1, 1, Map.of()));
        assertInstanceOf(SeqScanPlan.class, optimizer.optimize(Parser.parse(sql)));
        var scan = db.execute(sql).rows();
        assertEquals(expected, scan.size());
        catalog.updateStats(table, new TableStats(10000, 100, Map.of(
                "k", new ColumnStats(10000, Value.ofInt(1), Value.ofInt(10000), 0))));
        assertInstanceOf(IndexScanPlan.class, optimizer.optimize(Parser.parse(sql)));
        var indexed = db.execute(sql).rows();
        assertEquals(scan.size(), indexed.size());
        assertTrue(indexed.containsAll(scan));
    }

    @Test
    void indexedWritesRespectSnapshotsAndRollbackAcrossReopen() {
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE t (id INT, k INT)");
            db.execute("INSERT INTO t VALUES (1, 10)");
            db.execute("CREATE INDEX by_k ON t (k)");
            db.execute("INSERT INTO t VALUES (2, 10), (3, 20)");
            comparePlans(db, 10, 2);
            Transaction reader = db.begin();
            db.execute("UPDATE t SET k = 30 WHERE id = 1");
            db.execute("DELETE FROM t WHERE id = 2");
            assertEquals(2, db.execute("SELECT * FROM t WHERE k = 10", reader).size());
            db.commit(reader);
            comparePlans(db, 10, 0);
            comparePlans(db, 30, 1);
            Transaction writer = db.begin();
            db.execute("INSERT INTO t VALUES (4, 30)", writer);
            assertEquals(2, db.execute("SELECT * FROM t WHERE k = 30", writer).size());
            db.abort(writer);
            comparePlans(db, 30, 1);
        }
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            comparePlans(db, 10, 0);
            comparePlans(db, 20, 1);
            comparePlans(db, 30, 1);
        }
    }

    @Test
    void indexBuildIncludesPendingRowsButHonorsVisibility() {
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE t (id INT, k INT)");
            var pending = db.begin();
            db.execute("INSERT INTO t VALUES (1, 10)", pending);
            db.execute("CREATE INDEX by_k ON t (k)");
            comparePlans(db, 10, 0);
            db.commit(pending);
            comparePlans(db, 10, 1);
        }
    }

    @Test
    void abortedKeyChangeDoesNotHideOriginalAfterCrash() {
        VersionDb db = VersionDb.openWithoutVacuum(dir);
        db.execute("CREATE TABLE t (id INT, k INT)");
        db.execute("CREATE INDEX by_k ON t (k)");
        db.execute("INSERT INTO t VALUES (1, 10)");
        Transaction writer = db.begin();
        db.execute("UPDATE t SET k = 20 WHERE id = 1", writer);
        db.abort(writer);
        db.crash();
        try (VersionDb reopened = VersionDb.openWithoutVacuum(dir)) {
            comparePlans(reopened, 10, 1);
            comparePlans(reopened, 20, 0);
        }
    }

    @Test
    void trailingAbortDoesNotResurrectAfterTwoRestarts() {
        long aborted;
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            db.execute("CREATE TABLE t (id INT)");
            Transaction txn = db.begin();
            aborted = txn.xid;
            db.execute("INSERT INTO t VALUES (42)", txn);
            db.abort(txn);
        }
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            Transaction next = db.begin();
            assertTrue(next.xid > aborted);
            db.commit(next);
        }
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            assertEquals(0, db.execute("SELECT * FROM t").size());
        }
    }

    @Test
    void processExitPreservesSchemaIndexAndEveryHeapPage() throws Exception {
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), getClass().getName(), dir.toString())
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(45, TimeUnit.SECONDS));
            assertEquals(23, child.exitValue());
        } finally {
            child.destroyForcibly();
        }
        try (VersionDb db = VersionDb.openWithoutVacuum(dir)) {
            var rows = db.execute("SELECT k FROM t ORDER BY k").rows();
            assertEquals(80, rows.size());
            for (int i = 0; i < rows.size(); ++i) assertEquals(i, rows.get(i).get(0).asInt());
            comparePlans(db, 79, 1);
        }
    }

    public static void main(String[] args) {
        VersionDb db = VersionDb.openWithoutVacuum(Path.of(args[0]));
        db.execute("CREATE TABLE t (k INT, payload VARCHAR)");
        db.execute("CREATE INDEX by_k ON t (k)");
        var txn = db.begin();
        for (int i = 0; i < 80; ++i) {
            db.execute("INSERT INTO t VALUES (" + i + ", '" + "x".repeat(600) + "')", txn);
        }
        db.commit(txn);
        Runtime.getRuntime().halt(23);
    }
}
