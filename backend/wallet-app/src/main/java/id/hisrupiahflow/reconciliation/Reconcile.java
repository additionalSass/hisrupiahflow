package id.hisrupiahflow.reconciliation;

import id.hisrupiahflow.bankrail.BankClient;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.rail.*;
import java.io.*;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Reconcile {
  private final Store db;
  private final BankClient bank;
  private final TransactionTemplate snapshot;

  private record Difference(String kind, String ref, String expected, String actual) {}

  public Reconcile(Store db, BankClient bank, PlatformTransactionManager manager) {
    this.db = db;
    this.bank = bank;
    snapshot = new TransactionTemplate(manager);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  }

  @Scheduled(cron = "0 15 0 * * *", zone = "Asia/Jakarta")
  public void nightly() {
    run(LocalDate.now(ZoneId.of("Asia/Jakarta")).minusDays(1), null);
  }

  public Map<String, Object> run(LocalDate day, Map<String, Object> uploaded) {
    Map<String, Object> input = uploaded == null ? bank.statement(day) : uploaded;
    if (!(input.get("csv") instanceof String csv)
        || csv.length() > 2_000_000
        || !(input.get("manifest") instanceof Map<?, ?>))
      throw new IllegalArgumentException("Supply settlement CSV and its manifest.");
    var m = Wire.object(Wire.json(input.get("manifest")));
    if (!day.toString().equals(m.get("day")) || !Wire.digest(csv).equals(m.get("hash")))
      throw new IllegalArgumentException(
          "Statement day or content hash differs from its manifest.");
    for (String k : List.of("revision", "opening", "closing", "credits", "debits", "count"))
      if (m.get(k) == null || m.get(k).toString().length() > 100)
        throw new IllegalArgumentException("Missing manifest " + k);
    for (int attempt = 1; ; attempt++) {
      try {
        return snapshot.execute(
            st -> compare(day, csv, m, uploaded == null ? "MOCK_BANK" : "ADMIN_UPLOAD"));
      } catch (org.springframework.dao.DuplicateKeyException
          | org.springframework.dao.CannotSerializeTransactionException e) {
        if (attempt >= 3)
          throw new Fault(
              503, "RETRY_RECONCILIATION", "Another run is committing. Retry the same inputs.");
      }
    }
  }

  private Map<String, Object> compare(
      LocalDate day, String csv, Map<String, Object> m, String source) {
    var start = day.atStartOfDay(ZoneId.of("Asia/Jakarta")).toOffsetDateTime();
    var end = start.plusDays(1);
    var local =
        db.rows(
            """
            SELECT external_movement::text movement_ref,coalesce(original_id,id)::text order_ref,kind,amount::text,
            CASE WHEN posted.at>=? THEN 'LATE' ELSE 'ON_TIME' END timing FROM payment p JOIN LATERAL
            (SELECT max(at) at FROM journal WHERE payment_id=p.id AND effect IN ('CREDIT','CAPTURE','RETURN')) posted ON true
            WHERE external_movement IS NOT NULL AND booked_at>=? AND booked_at<? ORDER BY movement_ref
            """,
            end,
            start,
            end);
    var positions =
        db.rows(
            """
            SELECT w.wallet_id,w.available::text,w.held::text,coalesce(sum(CASE l.side WHEN 'D' THEN -l.amount ELSE l.amount END)
            FILTER(WHERE a.purpose='AVAILABLE'),0)::text recomputed_available,coalesce(sum(CASE l.side WHEN 'D' THEN -l.amount ELSE l.amount END)
            FILTER(WHERE a.purpose='HELD'),0)::text recomputed_held FROM wallet_position w JOIN ledger_account a ON a.wallet_id=w.wallet_id
            LEFT JOIN journal_line l ON l.account_id=a.id GROUP BY w.wallet_id ORDER BY w.wallet_id
            """);
    var states =
        db.rows(
            """
            SELECT p.id,p.kind,(SELECT s.state FROM state_event s WHERE s.payment_id=p.id AND s.at<? ORDER BY s.at DESC,s.id DESC LIMIT 1) state
            FROM payment p WHERE p.kind IN ('TOPUP','PAYOUT') AND p.created_at<? ORDER BY p.id
            """,
            end,
            end);
    var controls =
        db.one(
            """
            SELECT coalesce(sum(CASE WHEN l.side='D' THEN l.amount ELSE -l.amount END) FILTER(WHERE j.at<?),0)::text closing,
            coalesce(sum(CASE WHEN l.side='D' THEN l.amount ELSE -l.amount END),0)::text current
            FROM journal_line l JOIN journal j ON j.id=l.journal_id JOIN ledger_account a ON a.id=l.account_id WHERE a.purpose='CLEARING'
            """,
            end);
    Map<String, Object> localSnapshot =
        new TreeMap<>(
            Map.of(
                "movements",
                local,
                "positions",
                positions,
                "states",
                states,
                "controls",
                controls));
    String identity =
        Wire.digest(source + "|v1|" + Wire.json(new TreeMap<>(m)) + "|" + Wire.json(localSnapshot));
    UUID id = UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    if (db.count("SELECT count(*) FROM recon_run WHERE id=?", id) > 0) return detail(id);
    Map<String, Map<String, Object>> index = new HashMap<>();
    local.forEach(r -> index.put((String) r.get("movement_ref"), r));
    var differences = new ArrayList<Difference>();
    Set<String> seen = new HashSet<>();
    BigInteger in = BigInteger.ZERO, out = BigInteger.ZERO;
    int count = 0;
    try (var parser =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get()
            .parse(new StringReader(csv))) {
      if (!parser
          .getHeaderNames()
          .equals(List.of("movement_ref", "order_ref", "kind", "currency", "amount", "booked_at")))
        throw new IllegalArgumentException("Unexpected CSV header.");
      for (var r : parser) {
        if (++count > 25000 || !r.isConsistent())
          throw new IllegalArgumentException("Invalid statement row.");
        String ref = UUID.fromString(r.get("movement_ref")).toString(),
            order = UUID.fromString(r.get("order_ref")).toString(),
            kind = r.get("kind");
        var booked = Instant.parse(r.get("booked_at"));
        if (booked.isBefore(start.toInstant())
            || !booked.isBefore(end.toInstant())
            || !Set.of("TOPUP", "PAYOUT", "RETURN").contains(kind))
          throw new IllegalArgumentException("Invalid movement day or type.");
        if (!seen.add(ref))
          differences.add(new Difference("DUPLICATE", ref, "one movement", "row " + count));
        if (!"IDR".equals(r.get("currency")))
          differences.add(new Difference("CURRENCY_MISMATCH", ref, "IDR", r.get("currency")));
        long amount = Money.bank(r.get("amount"), "IDR");
        if (kind.equals("PAYOUT")) out = out.add(BigInteger.valueOf(amount));
        else in = in.add(BigInteger.valueOf(amount));
        var own = index.get(ref);
        if (own == null) {
          differences.add(new Difference("BANK_ONLY", order, "wallet clearing posting", ref));
          continue;
        }
        if (!own.get("amount").equals(Long.toString(amount)))
          differences.add(
              new Difference("AMOUNT_MISMATCH", ref, (String) own.get("amount"), r.get("amount")));
        if (!own.get("kind").equals(kind) || !own.get("order_ref").equals(order))
          differences.add(
              new Difference(
                  "REFERENCE_MISMATCH",
                  ref,
                  own.get("order_ref") + "/" + own.get("kind"),
                  order + "/" + kind));
        if (own.get("timing").equals("LATE"))
          differences.add(
              new Difference("TIMING", ref, "posted within business day", "posted later"));
      }
    } catch (IOException e) {
      throw new IllegalArgumentException("Invalid CSV.");
    }
    for (var r : local)
      if (!seen.contains(r.get("movement_ref")))
        differences.add(
            new Difference(
                "WALLET_ONLY", r.get("movement_ref").toString(), "bank movement", "missing"));
    check(differences, "COUNT", "manifest", m.get("count"), count);
    check(differences, "CREDIT_TOTAL", "manifest", m.get("credits"), in);
    check(differences, "DEBIT_TOTAL", "manifest", m.get("debits"), out);
    check(
        differences,
        "CLOSING_TOTAL",
        "manifest",
        m.get("closing"),
        new BigInteger(m.get("opening").toString()).add(in).subtract(out));
    check(differences, "CUTOFF_CLEARING", "clearing", m.get("closing"), controls.get("closing"));
    BigInteger liabilities = BigInteger.ZERO;
    for (var w : positions) {
      String ref = w.get("wallet_id").toString();
      check(differences, "POSITION", ref, w.get("recomputed_available"), w.get("available"));
      check(differences, "POSITION", ref, w.get("recomputed_held"), w.get("held"));
      liabilities =
          liabilities
              .add(new BigInteger(w.get("available").toString()))
              .add(new BigInteger(w.get("held").toString()));
    }
    check(differences, "SYSTEM_BALANCE", "clearing", liabilities, controls.get("current"));
    if (m.get("orders") instanceof Map<?, ?> orders) {
      for (var s : states) {
        String ref = s.get("id").toString();
        Object status = orders.get(ref);
        if (status == null) continue;
        String want =
            switch (status.toString()) {
              case "SETTLED", "RETURNED" -> s.get("kind").equals("TOPUP") ? "CREDITED" : "PAID";
              case "FAILED" -> s.get("kind").equals("TOPUP") ? "CLOSED_UNPAID" : "RELEASED";
              default -> s.get("kind").equals("TOPUP") ? "PENDING" : "SUBMITTED";
            };
        check(differences, "STATUS_DRIFT", ref, want, s.get("state"));
      }
    }
    db.update(
        "INSERT INTO recon_run(id,day,fingerprint,revision,source,input_csv,manifest,snapshot)"
            + " VALUES(?,?,?,?,?,?,?::jsonb,?::jsonb)",
        id,
        day,
        identity,
        m.get("revision"),
        source,
        csv,
        Wire.json(m),
        Wire.json(localSnapshot));
    for (var d : differences)
      db.update(
          "INSERT INTO finding(run_id,kind,reference,expected,actual) VALUES(?,?,?,?,?)",
          id,
          d.kind,
          d.ref,
          d.expected,
          d.actual);
    return detail(id);
  }

  private static void check(
      List<Difference> ds, String kind, String ref, Object expected, Object actual) {
    if (!Objects.toString(expected).equals(Objects.toString(actual)))
      ds.add(new Difference(kind, ref, Objects.toString(expected), Objects.toString(actual)));
  }

  public Map<String, Object> detail(UUID id) {
    var row = db.one("SELECT id,day,revision,source,at,manifest FROM recon_run WHERE id=?", id);
    row.put("findings", db.rows("SELECT * FROM finding WHERE run_id=? ORDER BY kind,id", id));
    return row;
  }
}
