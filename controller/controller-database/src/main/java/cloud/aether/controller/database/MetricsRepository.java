package cloud.aether.controller.database;

import cloud.aether.api.model.MetricSeries;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

/** Time series with automatic downsampling. */
public final class MetricsRepository {
    public static final int RAW_STEP = 15;
    private static final List<String> COLUMNS = List.of("cpu", "memory_mb", "heap_mb", "disk_mb", "rx", "tx", "players", "tps");

    public record Sample(String subjectType, String subjectId, Double cpu, Double memoryMb, Double heapMb, Double diskMb, Double rx, Double tx,
                         Double players, Double tps) {
    }

    private final Database db;

    public MetricsRepository(Database db) {
        this.db = db;
    }

    public void insert(Instant at, List<Sample> samples) {
        db.inTransaction(() -> samples.forEach(s -> db.jdbc().sql("""
            INSERT INTO metrics (subject_type, subject_id, step, at, cpu, memory_mb, heap_mb, disk_mb, rx, tx, players, tps)
            VALUES (:type, :id, :step, :at, :cpu, :memory, :heap, :disk, :rx, :tx, :players, :tps) ON CONFLICT DO NOTHING""")
            .param("type", s.subjectType()).param("id", s.subjectId()).param("step", RAW_STEP).param("at", Sql.time(at)).param("cpu", s.cpu())
            .param("memory", s.memoryMb()).param("heap", s.heapMb()).param("disk", s.diskMb()).param("rx", s.rx()).param("tx", s.tx())
            .param("players", s.players()).param("tps", s.tps()).update()));
    }

    /** Averages finished intervals of {@code fromStep} into {@code toStep}. Safe to repeat. */
    public void downsample(int fromStep, int toStep) {
        db.jdbc().sql("""
            INSERT INTO metrics (subject_type, subject_id, step, at, cpu, memory_mb, heap_mb, disk_mb, rx, tx, players, tps)
            SELECT subject_type, subject_id, :to, date_bin(make_interval(secs => :to), at, 'epoch') AS bin, avg(cpu), avg(memory_mb), avg(heap_mb),
                   avg(disk_mb), avg(rx), avg(tx), avg(players), avg(tps)
            FROM metrics
            WHERE step = :from AND at >= date_bin(make_interval(secs => :to), now(), 'epoch') - make_interval(secs => :to * 3)
              AND at < date_bin(make_interval(secs => :to), now(), 'epoch')
            GROUP BY subject_type, subject_id, bin ON CONFLICT DO NOTHING""").param("from", fromStep).param("to", toStep).update();
    }

    public void deleteOlderThan(int step, Duration age) {
        db.jdbc().sql("DELETE FROM metrics WHERE step = :step AND at < now() - make_interval(secs => :age)")
            .param("step", step).param("age", age.toSeconds()).update();
    }

    public MetricSeries query(String subjectType, String subjectId, int step, Instant from, Instant to) {
        var points = db.jdbc().sql("""
            SELECT * FROM metrics WHERE subject_type = :type AND subject_id = :id AND step = :step AND at BETWEEN :from AND :to ORDER BY at""")
            .param("type", subjectType).param("id", subjectId).param("step", step).param("from", Sql.time(from)).param("to", Sql.time(to))
            .query((row, i) -> {
                var values = new LinkedHashMap<String, Double>();
                for (var column : COLUMNS) {
                    var value = Sql.decimal(row, column);
                    if (value != null) {
                        values.put(column, value);
                    }
                }
                return new MetricSeries.Point(Sql.instant(row, "at"), values);
            }).list();
        return new MetricSeries(subjectType, subjectId, step, points);
    }
}
