package id.hisrupiahflow.core;

import id.hisrupiahflow.rail.Wire;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class Store {
  public final JdbcTemplate jdbc;
  public final TransactionTemplate tx;

  public Store(JdbcTemplate jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  public List<Map<String, Object>> rows(String sql, Object... args) {
    return jdbc.query(
        "SELECT row_to_json(q)::text FROM (" + sql + ") q",
        (rs, n) -> Wire.object(rs.getString(1)),
        args);
  }

  public Map<String, Object> one(String sql, Object... args) {
    return rows(sql, args).stream()
        .findFirst()
        .orElseThrow(() -> new Fault(404, "NOT_FOUND", "Resource unavailable."));
  }

  public int update(String sql, Object... args) {
    return jdbc.update(sql, args);
  }

  public long count(String sql, Object... args) {
    return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, args));
  }

  public void call(String sql, Object... args) {
    jdbc.query(sql, rs -> {}, args);
  }

  public <T> T transaction(Supplier<T> action) {
    return tx.execute(status -> action.get());
  }

  public static UUID id(Map<String, Object> m, String key) {
    return UUID.fromString(Wire.field(m, key));
  }

  public static String str(Map<String, Object> m, String key) {
    return Objects.toString(m.get(key), "");
  }
}
