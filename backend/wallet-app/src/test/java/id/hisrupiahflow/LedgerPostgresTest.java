package id.hisrupiahflow;

import static org.junit.jupiter.api.Assertions.*;

import id.hisrupiahflow.access.Otp;
import id.hisrupiahflow.bankrail.Inbox;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.payments.*;
import id.hisrupiahflow.rail.*;
import id.hisrupiahflow.wallet.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerPostgresTest {
  private PostgreSQLContainer<?> container;
  private Store db;
  private Payments pay;
  private Wallets wallets;
  private Inbox inbox;
  private Otp otp;

  @BeforeAll
  void database() {
    String url = System.getenv("HRF_TEST_JDBC_URL"),
        user = System.getenv().getOrDefault("HRF_TEST_DB_USER", "postgres"),
        pw = System.getenv().getOrDefault("HRF_TEST_DB_PASSWORD", "");
    if (url == null) {
      container = new PostgreSQLContainer<>("postgres:18.3").withDatabaseName("hrf_test");
      container.start();
      url = container.getJdbcUrl();
      user = container.getUsername();
      pw = container.getPassword();
    }
    if (!url.split("\\?", 2)[0].endsWith("_test"))
      throw new IllegalStateException("Use a dedicated database ending in _test.");
    var ds = new DriverManagerDataSource(url, user, pw);
    var sql = new JdbcTemplate(ds);
    sql.execute(
        "DO $$ BEGIN IF NOT EXISTS(SELECT FROM pg_roles WHERE rolname='wallet_app') THEN CREATE"
            + " ROLE wallet_app; END IF; END $$");
    Flyway.configure().dataSource(ds).load().migrate();
    db = new Store(sql, new TransactionTemplate(new DataSourceTransactionManager(ds)));
    wallets = new Wallets(db);
    otp =
        new Otp(
            db,
            new id.hisrupiahflow.access.Identity(db),
            wallets,
            new org.springframework.mail.javamail.JavaMailSenderImpl(),
            "test-only-pepper");
    pay = new Payments(db, otp, true);
    inbox = new Inbox(db, pay);
  }

  @AfterAll
  void close() {
    if (container != null) container.stop();
  }

  private UUID wallet() {
    UUID id = UUID.randomUUID();
    db.update(
        "INSERT INTO app_user(id,handle,display_name,email) VALUES(?,?,?,?)",
        id,
        id.toString(),
        "Fixture",
        id + "@example.test");
    wallets.provision(id);
    return id;
  }

  private UUID pending(UUID owner, String kind, long amount, UUID other) {
    UUID id = UUID.randomUUID();
    db.update(
        "INSERT INTO payment(id,kind,owner_id,recipient_id,amount,method,state)"
            + " VALUES(?,?,?,?,?,'FIXTURE',?)",
        id,
        kind,
        owner,
        other,
        amount,
        kind.equals("TOPUP") ? "PENDING" : "PREPARED");
    return id;
  }

  private Wire.Fact settled(UUID id, UUID actor, long n) {
    return new Wire.Fact(
        id,
        actor,
        "TOPUP",
        Money.bankValue(n),
        "IDR",
        "SETTLED",
        2,
        UUID.randomUUID(),
        UUID.randomUUID(),
        null,
        Instant.now());
  }

  private void fund(UUID actor, long n) {
    UUID p = pending(actor, "TOPUP", n, null);
    db.transaction(
        () -> {
          inbox.record(settled(p, actor, n));
          return true;
        });
    inbox.next();
  }

  private long balance(UUID id) {
    return db.count("SELECT available FROM wallet_position WHERE wallet_id=?", id);
  }

  @Test
  void competingSpendsPostExactlyOnce() throws Exception {
    UUID a = wallet(), b = wallet(), c = wallet();
    fund(a, 1_000_000);
    UUID p = pending(a, "P2P", 800_000, b), q = pending(a, "P2P", 800_000, c);
    var start = new CyclicBarrier(2);
    try (var exec = Executors.newFixedThreadPool(2)) {
      var results = new ArrayList<Future<Integer>>();
      for (var id : List.of(p, q))
        results.add(
            exec.submit(
                () -> {
                  start.await(5, TimeUnit.SECONDS);
                  return db.transaction(() -> pay.confirm(a, "test", id, "P2P")).status();
                }));
      var codes = new ArrayList<Integer>();
      for (var r : results) codes.add(r.get(10, TimeUnit.SECONDS));
      Collections.sort(codes);
      assertEquals(List.of(200, 409), codes);
    }
    assertEquals(200_000, balance(a));
    assertEquals(800_000, balance(b) + balance(c));
  }

  @Test
  void duplicateCommandsAndDuplicateNotifications() {
    UUID a = wallet(), b = wallet(), top = pending(a, "TOPUP", 900, null);
    var f = settled(top, a, 900);
    var delivery = new Wire.Delivery("hrf-bank", "hrf-wallet", Wire.token(), Instant.now(), f);
    db.transaction(
        () -> {
          inbox.accept(delivery, "same");
          inbox.accept(delivery, "same");
          inbox.record(f);
          return true;
        });
    inbox.next();
    assertEquals(900, balance(a));
    UUID id = pending(a, "P2P", 500, b);
    var commands = new Commands(db);
    for (int i = 0; i < 2; i++)
      assertEquals(
          200,
          commands
              .run(
                  a,
                  "confirm",
                  "stable-key",
                  Map.of("id", id),
                  () -> pay.confirm(a, "test", id, "P2P"))
              .getStatusCode()
              .value());
    assertThrows(
        Fault.class,
        () ->
            commands.run(
                a,
                "confirm",
                "stable-key",
                Map.of("id", UUID.randomUUID()),
                () -> pay.confirm(a, "test", id, "P2P")));
    assertEquals(400, balance(a));
    assertEquals(500, balance(b));
    assertEquals(1, db.count("SELECT count(*) FROM journal WHERE payment_id=?", id));
    assertThrows(Fault.class, () -> new Views(db).receipt(wallet(), id, false));
  }

  @Test
  void journalGuardRejectsEmptyUnbalancedAndUnauthorizedWrites() {
    UUID a = wallet(), p = pending(a, "TOPUP", 250, null);
    assertThrows(
        RuntimeException.class,
        () ->
            db.transaction(
                () -> {
                  db.update("INSERT INTO journal(payment_id,effect) VALUES(?,'CREDIT')", p);
                  return true;
                }));
    assertThrows(
        RuntimeException.class,
        () ->
            db.transaction(
                () -> {
                  UUID j = UUID.randomUUID();
                  db.update("INSERT INTO journal(id,payment_id,effect) VALUES(?,?,'CREDIT')", j, p);
                  db.update(
                      "INSERT INTO journal_line SELECT ?,id,'D',12,'IDR' FROM ledger_account WHERE"
                          + " purpose='CLEARING'",
                      j);
                  return true;
                }));
    assertThrows(
        RuntimeException.class,
        () ->
            db.transaction(
                () -> {
                  db.jdbc.execute("SET LOCAL ROLE wallet_app");
                  db.update("UPDATE wallet_position SET available=1 WHERE wallet_id=?", a);
                  return true;
                }));
    assertEquals(0, db.count("SELECT count(*) FROM journal WHERE payment_id=?", p));
  }

  @Test
  void rollbackAfterLedgerCallIsAtomic() {
    UUID a = wallet(), b = wallet();
    fund(a, 500);
    UUID p = pending(a, "P2P", 200, b);
    assertThrows(
        IllegalStateException.class,
        () ->
            db.transaction(
                () -> {
                  db.call("SELECT post_effect(?,'TRANSFER')", p);
                  throw new IllegalStateException("injected rollback");
                }));
    assertEquals(500, balance(a));
    assertEquals(0, balance(b));
    assertEquals(0, db.count("SELECT count(*) FROM journal WHERE payment_id=?", p));
  }

  @Test
  void payoutReleaseAndLatePending() {
    UUID a = wallet();
    fund(a, 1000);
    UUID p = pending(a, "PAYOUT", 600, null);
    assertThrows(Fault.class, () -> db.transaction(() -> pay.confirm(a, "test", p, "PAYOUT")));
    db.update(
        "INSERT INTO"
            + " otp_challenge(id,actor,session_binding,purpose,intent,digest,expires_at,verified)"
            + " VALUES(?,?,'test','ACTION',?,'fixture',now()+interval '1 minute',true)",
        UUID.randomUUID(),
        a,
        p);
    db.transaction(() -> pay.confirm(a, "test", p, "PAYOUT"));
    assertEquals(400, balance(a));
    db.transaction(() -> pay.cancel(a, p));
    assertEquals(1000, balance(a));
    assertEquals(0, db.count("SELECT reserved FROM limit_day WHERE wallet_id=?", a));
    assertThrows(Fault.class, () -> db.transaction(() -> pay.cancel(a, p)));
    UUID top = pending(a, "TOPUP", 50, null);
    var success = settled(top, a, 50);
    db.transaction(
        () -> {
          inbox.record(success);
          return true;
        });
    inbox.next();
    db.transaction(
        () -> {
          inbox.record(
              new Wire.Fact(
                  top,
                  a,
                  "TOPUP",
                  "50.00",
                  "IDR",
                  "PENDING",
                  1,
                  UUID.randomUUID(),
                  null,
                  null,
                  Instant.now()));
          return true;
        });
    inbox.next();
    assertEquals(1050, balance(a));
    assertEquals("CREDITED", db.one("SELECT state FROM payment WHERE id=?", top).get("state"));
  }

  @Test
  void reciprocalTransfersUseConsistentLockOrder() throws Exception {
    UUID a = wallet(), b = wallet();
    fund(a, 1000);
    fund(b, 1000);
    UUID ab = pending(a, "P2P", 700, b), ba = pending(b, "P2P", 700, a);
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first =
          pool.submit(
              () -> {
                gate.await();
                return db.transaction(() -> pay.confirm(a, "s", ab, "P2P"));
              });
      var second =
          pool.submit(
              () -> {
                gate.await();
                return db.transaction(() -> pay.confirm(b, "s", ba, "P2P"));
              });
      assertEquals(200, first.get(10, TimeUnit.SECONDS).status());
      assertEquals(200, second.get(10, TimeUnit.SECONDS).status());
    }
    assertEquals(1000, balance(a));
    assertEquals(1000, balance(b));
  }

  @Test
  void concurrentSameKeyReplaysOneReceipt() throws Exception {
    UUID a = wallet(), b = wallet(), ref = pending(a, "P2P", 100, b);
    fund(a, 1000);
    var commands = new Commands(db);
    var gate = new CyclicBarrier(2);
    Callable<Integer> submit =
        () -> {
          gate.await();
          return commands
              .run(
                  a,
                  "confirm",
                  "repeatable-command",
                  Map.of("id", ref),
                  () -> pay.confirm(a, "s", ref, "P2P"))
              .getStatusCode()
              .value();
        };
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(submit);
      var second = pool.submit(submit);
      assertEquals(200, first.get(10, TimeUnit.SECONDS));
      assertEquals(200, second.get(10, TimeUnit.SECONDS));
    }
    assertEquals(900, balance(a));
    assertEquals(100, balance(b));
  }

  @Test
  void amountConflictIsRetainedAndNeverCredits() {
    UUID a = wallet(), top = pending(a, "TOPUP", 600, null);
    var event = settled(top, a, 601);
    db.transaction(
        () -> {
          inbox.record(event);
          return true;
        });
    inbox.next();
    assertEquals(0, balance(a));
    assertEquals(
        "REVIEW",
        db.one("SELECT status FROM provider_inbox WHERE event_id=?", event.eventId())
            .get("status"));
  }

  @Test
  void limitAndExactStepUpThreshold() {
    UUID a = wallet(), b = wallet();
    fund(a, 5_000_000);
    UUID high = pending(a, "P2P", 2_000_000, b);
    Fault denied =
        assertThrows(
            Fault.class, () -> db.transaction(() -> pay.confirm(a, "session", high, "P2P")));
    assertEquals("STEP_UP_REQUIRED", denied.code);
    assertEquals(5_000_000, balance(a));
    db.update(
        "INSERT INTO limit_day(wallet_id,day,used) VALUES(?,(now() AT TIME ZONE"
            + " 'Asia/Jakarta')::date,9999999)",
        a);
    UUID limit = pending(a, "P2P", 2, b);
    assertEquals(
        "LIMIT_EXCEEDED",
        db.transaction(() -> pay.confirm(a, "session", limit, "P2P")).body().get("code"));
  }

  @Test
  void releasesReservationAgainstItsOriginalDay() {
    UUID a = wallet();
    fund(a, 700);
    UUID id = pending(a, "PAYOUT", 400, null);
    db.update(
        "INSERT INTO"
            + " otp_challenge(id,actor,session_binding,purpose,intent,digest,expires_at,verified)"
            + " VALUES(?,?,'s','ACTION',?,'fixture',now()+interval '1 minute',true)",
        UUID.randomUUID(),
        a,
        id);
    db.transaction(() -> pay.confirm(a, "s", id, "PAYOUT"));
    db.update("UPDATE limit_day SET day=day-1 WHERE wallet_id=?", a);
    db.update("UPDATE payment SET quota_date=quota_date-1 WHERE id=?", id);
    db.transaction(() -> pay.cancel(a, id));
    assertEquals(700, balance(a));
    assertEquals(0, db.count("SELECT reserved FROM limit_day WHERE wallet_id=?", a));
  }
}
