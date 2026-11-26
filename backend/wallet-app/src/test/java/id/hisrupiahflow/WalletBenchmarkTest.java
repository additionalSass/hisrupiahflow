package id.hisrupiahflow;

import static org.junit.jupiter.api.Assertions.*;

import com.zaxxer.hikari.*;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.payments.*;
import id.hisrupiahflow.rail.Wire;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "HRF_BENCHMARK", matches = "true")
class WalletBenchmarkTest {
  private record Sample(boolean confirm, long micros) {}

  @Test
  void distributedConfirmationsAndHistory() throws Exception {
    String url = Objects.requireNonNull(System.getenv("HRF_TEST_JDBC_URL"));
    if (!url.split("\\?", 2)[0].endsWith("_bench_test"))
      throw new IllegalArgumentException("Use a NEW database ending in _bench_test.");
    var owner =
        new DriverManagerDataSource(
            url,
            System.getenv().getOrDefault("HRF_TEST_DB_USER", "postgres"),
            System.getenv().getOrDefault("HRF_TEST_DB_PASSWORD", ""));
    var seed = new JdbcTemplate(owner);
    seed.execute(
        "DO $$ BEGIN IF NOT EXISTS(SELECT FROM pg_roles WHERE rolname='wallet_app') THEN CREATE"
            + " ROLE wallet_app LOGIN; END IF; END $$");
    Flyway.configure().dataSource(owner).load().migrate();
    assertEquals(
        0,
        seed.queryForObject("SELECT count(*) FROM wallet", Integer.class),
        "A fresh dedicated benchmark database is required.");
    seed.execute(
        "INSERT INTO app_user(id,handle,display_name,email) SELECT"
            + " md5('bench-'||n)::uuid,'bench-'||n,'Load user '||n,n||'@load.test' FROM"
            + " generate_series(1,10000)n");
    seed.execute(
        "INSERT INTO wallet(id,number,receive_token) SELECT"
            + " md5('bench-'||n)::uuid,'71'||lpad(n::text,10,'0'),md5('qr-'||n) FROM"
            + " generate_series(1,10000)n");
    seed.execute("INSERT INTO wallet_position(wallet_id,available) SELECT id,5000000 FROM wallet");
    seed.execute(
        "INSERT INTO ledger_account(wallet_id,purpose) SELECT id,p FROM wallet CROSS JOIN"
            + " (VALUES('AVAILABLE'),('HELD')) AS kinds(p)");
    var tx = new TransactionTemplate(new DataSourceTransactionManager(owner));
    for (int batch = 0; batch < 50; batch++) {
      int lo = batch * 10000 + 1, hi = lo + 9999;
      tx.executeWithoutResult(
          status -> {
            seed.update(
                """
                INSERT INTO payment(id,owner_id,kind,amount,method,state)
                SELECT md5('fund-'||n)::uuid,md5('bench-'||((n-1)%10000+1))::uuid,'TOPUP',100000,'SEED','CREDITED'
                FROM generate_series(?,?) n
                """,
                lo, hi);
            seed.update(
                "INSERT INTO journal(id,payment_id,effect) SELECT"
                    + " md5('fund-'||n)::uuid,md5('fund-'||n)::uuid,'CREDIT' FROM"
                    + " generate_series(?,?) n",
                lo,
                hi);
            seed.update(
                """
                INSERT INTO journal_line(journal_id,account_id,side,amount)
                SELECT md5('fund-'||n)::uuid,a.id,'C',100000 FROM generate_series(?,?) n JOIN ledger_account a
                ON a.wallet_id=md5('bench-'||((n-1)%10000+1))::uuid AND a.purpose='AVAILABLE'
                UNION ALL SELECT md5('fund-'||n)::uuid,a.id,'D',100000 FROM generate_series(?,?) n CROSS JOIN ledger_account a WHERE a.purpose='CLEARING'
                """,
                lo, hi, lo, hi);
          });
    }
    seed.execute("ANALYZE");
    var ids =
        seed.queryForList("SELECT wallet_id FROM wallet_position ORDER BY wallet_id", UUID.class);
    var cfg = new HikariConfig();
    cfg.setJdbcUrl(url);
    cfg.setUsername("wallet_app");
    cfg.setPassword(System.getenv().getOrDefault("HRF_BENCH_APP_PASSWORD", ""));
    cfg.setMaximumPoolSize(8);
    try (var pool = new HikariDataSource(cfg);
        var executor = Executors.newFixedThreadPool(8)) {
      var db =
          new Store(
              new JdbcTemplate(pool),
              new TransactionTemplate(new DataSourceTransactionManager(pool)));
      var payments = new Payments(db, null, false);
      var commands = new Commands(db);
      var views = new Views(db);
      var results = new ConcurrentLinkedQueue<Sample>();
      var errors = new ConcurrentLinkedQueue<String>();
      var completed = new AtomicInteger();
      int warm = Integer.parseInt(System.getenv().getOrDefault("HRF_BENCH_WARM_SECONDS", "120"));
      int seconds = Integer.parseInt(System.getenv().getOrDefault("HRF_BENCH_SECONDS", "300"));
      long start = System.nanoTime();
      int total = (warm + seconds) * 20;
      for (int i = 0; i < total; i++) {
        long delay = start + i * 50_000_000L - System.nanoTime();
        if (delay > 0) TimeUnit.NANOSECONDS.sleep(delay);
        final int n = i;
        final boolean measured = i >= warm * 20;
        executor.execute(
            () -> {
              try {
                UUID a = ids.get(n % ids.size()),
                    b = ids.get((n + 123) % ids.size()),
                    ref = UUID.randomUUID();
                db.update(
                    "INSERT INTO payment(id,kind,owner_id,recipient_id,amount,method,state)"
                        + " VALUES(?,'P2P',?,?,1,'ACCOUNT_NUMBER','PREPARED')",
                    ref,
                    a,
                    b);
                long before = System.nanoTime();
                var r =
                    commands.run(
                        a,
                        "bench",
                        ref.toString(),
                        Map.of("id", ref),
                        () -> payments.confirm(a, "bench", ref, "P2P"));
                if (r.getStatusCode().value() != 200) throw new IllegalStateException("Declined");
                if (measured) results.add(new Sample(true, (System.nanoTime() - before) / 1000));
                if (n % 4 == 0) {
                  before = System.nanoTime();
                  views.history(a, false, null, null, null, null);
                  if (measured) results.add(new Sample(false, (System.nanoTime() - before) / 1000));
                }
                completed.incrementAndGet();
              } catch (Exception e) {
                errors.add(e.toString());
              }
            });
      }
      executor.shutdown();
      assertTrue(executor.awaitTermination(45, TimeUnit.SECONDS));
      assertTrue(errors.isEmpty(), errors.toString());
      assertEquals(total, completed.get());
      long violations =
          seed.queryForObject(
              """
              WITH actual AS(SELECT a.wallet_id,sum(CASE WHEN l.side='C' THEN l.amount ELSE -l.amount END) available
              FROM ledger_account a JOIN journal_line l ON l.account_id=a.id WHERE a.purpose='AVAILABLE' GROUP BY a.wallet_id)
              SELECT count(*) FROM actual a JOIN wallet_position p ON p.wallet_id=a.wallet_id WHERE p.available<>a.available OR p.held<>0
              """,
              Long.class);
      assertEquals(0, violations);
      var report = new LinkedHashMap<String, Object>();
      report.put("wallets", 10000);
      report.put("initialJournalLines", 1000000);
      report.put("warmupSeconds", warm);
      report.put("measuredSeconds", seconds);
      report.put("confirmations", seconds * 20);
      report.put("historyReads", seconds * 5);
      report.put("poolSize", 8);
      report.put("errors", errors.size());
      report.put("positionMismatches", violations);
      for (boolean confirm : List.of(true, false)) {
        var sorted =
            results.stream()
                .filter(v -> v.confirm == confirm)
                .map(Sample::micros)
                .sorted()
                .toList();
        for (int percentile : List.of(50, 95, 99))
          report.put(
              (confirm ? "confirm" : "history") + "P" + percentile + "Ms",
              sorted.get((int) Math.ceil(sorted.size() * percentile / 100.0) - 1) / 1000.0);
      }
      Files.writeString(Path.of("target/benchmark.json"), Wire.json(report));
      System.out.println("HRF_BENCHMARK_RESULT " + Wire.json(report));
    }
  }
}
