package cloud.aether.controller.database;

import cloud.aether.common.util.Json;
import org.postgresql.util.PGobject;
import tools.jackson.databind.JavaType;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Conversions between PostgreSQL and Java types. */
final class Sql {
    private static final JavaType STRINGS = Json.mapper().getTypeFactory().constructCollectionType(List.class, String.class);
    private static final JavaType STRING_MAP = Json.mapper().getTypeFactory().constructMapType(Map.class, String.class, String.class);
    private static final JavaType OBJECT_MAP = Json.mapper().getTypeFactory().constructMapType(Map.class, String.class, Object.class);

    private Sql() {
    }

    static PGobject json(Object value) {
        try {
            var object = new PGobject();
            object.setType("jsonb");
            object.setValue(value == null ? null : Json.write(value));
            return object;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static Timestamp time(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    static <T> T read(ResultSet row, String column, Class<T> type) throws SQLException {
        var value = row.getString(column);
        return value == null ? null : Json.read(value, type);
    }

    static List<String> strings(ResultSet row, String column) throws SQLException {
        return Json.mapper().readValue(row.getString(column), STRINGS);
    }

    static Map<String, String> stringMap(ResultSet row, String column) throws SQLException {
        return Json.mapper().readValue(row.getString(column), STRING_MAP);
    }

    static Map<String, Object> objectMap(ResultSet row, String column) throws SQLException {
        return Json.mapper().readValue(row.getString(column), OBJECT_MAP);
    }

    static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    static Double decimal(ResultSet row, String column) throws SQLException {
        double value = row.getDouble(column);
        return row.wasNull() ? null : value;
    }

    static String truncate(String text, int length) {
        return text == null || text.length() <= length ? text : text.substring(0, length);
    }
}
