# Collecting equality statistics for B+ tree lookups

After loading a table and creating its indexes, call `db.analyze("events")`. It scans a transaction snapshot, counts visible rows and tracks distinct non-null keys for each indexed column. Statistics are in memory. Refresh after a reopen or major writes. Exact counting needs space proportional to the distinct keys. Only equality estimates use the new distinct counts.

## Reproduction

From the repository root, run the following sequence on JDK 26.

    mvn -q compile
    javac -cp target/classes -d target benchmarks/Point.java
    for run in 1 2 3; do java -Xmx1600m -XX:ActiveProcessorCount=3 -cp target:target/classes Point; done

Each fresh database has 20,000 rows and the same existing B+ tree in both phases. The harness asserts a sequential plan before collection, an index scan after, and validates both fields in every answer. Each phase times SQL parsing, planning and execution in an explicit read transaction, excluding commit. Seed 42, 100 warmups, then 1,000 identical point queries per phase. The last phase checks another 100,000 indexed queries per run.

|Run|Before p50 µs|After p50 µs|Before p95 µs|After p95 µs|100k indexed p95 µs|Analyze ms|
|---|---:|---:|---:|---:|---:|---:|
|1|8842.56|28.79|23125.58|61.32|32.84|130|
|2|8243.53|27.82|42463.10|62.55|27.94|249|
|3|8487.44|28.14|50247.76|72.04|27.36|320|

The median of the three p50 values fell from 8.49 ms to 28.14 µs. The high baseline p95 variance reflects a shared ARM64 host. The baseline always runs first, so JVM warmup can favor later phases. These are local read costs for selective predicates, excluding the one-time analysis cost. Autocommit also pays for WAL sync.
