package id.hisrupiahflow.bank;

import id.hisrupiahflow.rail.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class BankService {
  final JdbcTemplate sql;

  public BankService(JdbcTemplate sql) {
    this.sql = sql;
  }

  private Map<String, Object> row(String query, Object... args) {
    return sql
        .query(
            "SELECT row_to_json(q)::text FROM (" + query + ") q",
            (r, i) -> Wire.object(r.getString(1)),
            args)
        .stream()
        .findFirst()
        .orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown bank reference."));
  }

  private Map<String, Object> order(UUID ref) {
    return row("SELECT * FROM bank_order WHERE ref=? FOR UPDATE", ref);
  }

  private long amount(Map<String, Object> r) {
    return ((Number) r.get("amount")).longValue();
  }

  @Transactional
  public Map<String, Object> register(Wire.Order cmd, String expected) {
    if (!expected.equals(cmd.type())
        || !Set.of("NORMAL", "DELAY", "FAIL", "DUPLICATE", "LATE_PENDING").contains(cmd.scenario()))
      throw new IllegalArgumentException("Invalid order.");
    long value = Money.bank(cmd.value(), cmd.currency());
    String ben = Objects.toString(cmd.beneficiary(), "");
    if (value > (expected.equals("TOPUP") ? 10_000_000L : 5_000_000L)
        || expected.equals("PAYOUT") && !ben.equals("OWN-MOCK-IDR"))
      throw new IllegalArgumentException("Invalid amount or beneficiary.");
    boolean created =
        sql.update(
                "INSERT INTO bank_order(ref,owner_id,kind,amount,beneficiary,scenario,token)"
                    + " VALUES(?,?,?,?,?,?,?) ON CONFLICT(ref) DO NOTHING",
                cmd.ref(),
                cmd.owner(),
                expected,
                value,
                ben,
                cmd.scenario(),
                Wire.token())
            == 1;
    var r = order(cmd.ref());
    if (!cmd.owner().toString().equals(r.get("owner_id"))
        || !cmd.type().equals(r.get("kind"))
        || amount(r) != value
        || !ben.equals(r.get("beneficiary"))
        || !cmd.scenario().equals(r.get("scenario")))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Conflicting partner reference.");
    if (created) {
      event(
          r,
          "PENDING",
          1,
          null,
          null,
          Instant.now(),
          cmd.scenario().equals("LATE_PENDING") ? 20 : 0);
      if (expected.equals("PAYOUT") && !cmd.scenario().equals("DELAY"))
        finish(r, !cmd.scenario().equals("FAIL"));
    }
    return Map.of(
        "partnerReferenceNo",
        cmd.ref(),
        "bankReferenceNo",
        r.get("bank_ref"),
        "token",
        r.get("token"));
  }

  @Transactional
  public Map<String, Object> pay(UUID ref, UUID actor, String token) {
    var r = order(ref);
    if (!"TOPUP".equals(r.get("kind"))
        || !actor.toString().equals(r.get("owner_id"))
        || !token.equals(r.get("token"))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    if ("PENDING".equals(r.get("status"))) {
      boolean expired =
          sql.queryForObject(
              "SELECT expires_at<=now() FROM bank_order WHERE ref=?", Boolean.class, ref);
      finish(r, !expired && !r.get("scenario").equals("FAIL"));
    }
    return Map.of("ref", ref, "accepted", true);
  }

  private void finish(Map<String, Object> r, boolean success) {
    UUID ref = UUID.fromString((String) r.get("ref")),
        owner = UUID.fromString((String) r.get("owner_id"));
    long n = amount(r);
    boolean topup = "TOPUP".equals(r.get("kind"));
    if (success && topup)
      success =
          sql.update(
                  "UPDATE bank_account SET balance=balance-? WHERE owner_id=? AND balance>=?",
                  n,
                  owner,
                  n)
              == 1;
    if (success && !topup)
      sql.update("UPDATE bank_account SET balance=balance+? WHERE owner_id=?", n, owner);
    UUID movement = success ? UUID.randomUUID() : null;
    Instant now = Instant.now();
    if (success)
      sql.update(
          "INSERT INTO movement(id,ref,owner_id,kind,amount,booked_at) VALUES(?,?,?,?,?,?)",
          movement,
          ref,
          owner,
          r.get("kind"),
          n,
          now.atOffset(ZoneOffset.UTC));
    String status = success ? "SETTLED" : "FAILED";
    sql.update("UPDATE bank_order SET status=? WHERE ref=?", status, ref);
    event(r, status, 2, movement, null, now, 0);
  }

  private void event(
      Map<String, Object> o,
      String status,
      int version,
      UUID move,
      UUID original,
      Instant now,
      int delay) {
    UUID id = UUID.randomUUID(), ref = UUID.fromString((String) o.get("ref"));
    var fact =
        new Wire.Fact(
            ref,
            UUID.fromString((String) o.get("owner_id")),
            (String) o.get("kind"),
            Money.bankValue(amount(o)),
            "IDR",
            status,
            version,
            id,
            move,
            original,
            now);
    int required = "DUPLICATE".equals(o.get("scenario")) && version == 2 ? 2 : 1;
    sql.update(
        "INSERT INTO bank_event(id,ref,version,payload,required,due)"
            + " VALUES(?,?,?,?,?,now()+?*interval '1 second')",
        id,
        ref,
        version,
        Wire.json(fact),
        required,
        delay);
  }

  @Transactional
  public void tick() {
    var jobs =
        sql.queryForList(
            """
            SELECT ref FROM bank_order WHERE status='PENDING' AND
            ((kind='TOPUP' AND expires_at<=now()) OR (kind='PAYOUT' AND scenario='DELAY' AND created_at<now()-interval '15 seconds'))
            ORDER BY created_at LIMIT 16 FOR UPDATE SKIP LOCKED
            """,
            UUID.class);
    for (UUID id : jobs) {
      var r = order(id);
      finish(r, "PAYOUT".equals(r.get("kind")));
    }
  }

  @Transactional
  public Map<String, Object> returned(UUID ref) {
    var o = order(ref);
    if (!"PAYOUT".equals(o.get("kind"))) throw new IllegalArgumentException("Expected a payout.");
    if ("RETURNED".equals(o.get("status"))) return Map.of("accepted", true);
    if (!"SETTLED".equals(o.get("status")))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Payout is not paid.");
    UUID owner = UUID.fromString((String) o.get("owner_id"));
    long n = amount(o);
    if (sql.update(
            "UPDATE bank_account SET balance=balance-? WHERE owner_id=? AND balance>=?",
            n,
            owner,
            n)
        != 1)
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient external balance.");
    UUID movement = UUID.randomUUID();
    Instant now = Instant.now();
    UUID original =
        sql.queryForObject(
            "SELECT id FROM movement WHERE ref=? AND kind='PAYOUT'", UUID.class, ref);
    sql.update(
        "INSERT INTO movement VALUES(?,?,?,?,?,?)",
        movement,
        ref,
        owner,
        "RETURN",
        n,
        now.atOffset(ZoneOffset.UTC));
    sql.update("UPDATE bank_order SET status='RETURNED' WHERE ref=?", ref);
    event(o, "RETURNED", 3, movement, original, now, 0);
    return Map.of("accepted", true);
  }

  public List<Wire.Fact> facts(UUID ref) {
    orderExists(ref);
    return sql.query(
        "SELECT payload FROM bank_event WHERE ref=? ORDER BY version",
        (r, i) -> Wire.JSON.readValue(r.getString(1), Wire.Fact.class),
        ref);
  }

  private void orderExists(UUID ref) {
    row("SELECT ref FROM bank_order WHERE ref=?", ref);
  }

  public Map<String, Object> balance(UUID owner) {
    return row(
        "SELECT owner_id,balance::text,'IDR' currency FROM bank_account WHERE owner_id=?", owner);
  }

  @Transactional(
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,
      readOnly = true)
  public Map<String, Object> statement(LocalDate day) {
    var start = day.atStartOfDay(ZoneId.of("Asia/Jakarta")).toOffsetDateTime();
    var end = start.plusDays(1);
    String csv =
        "movement_ref,order_ref,kind,currency,amount,booked_at\n"
            + String.join(
                "",
                sql.query(
                    """
                    SELECT id,ref,kind,amount,booked_at FROM movement WHERE kind<>'OPENING' AND booked_at>=? AND booked_at<? ORDER BY booked_at,id
                    """,
                    (r, i) ->
                        r.getString(1)
                            + ","
                            + r.getString(2)
                            + ","
                            + r.getString(3)
                            + ",IDR,"
                            + Money.bankValue(r.getLong(4))
                            + ","
                            + r.getObject(5, OffsetDateTime.class).toInstant()
                            + "\n",
                    start,
                    end));
    var totals =
        row(
            """
            SELECT coalesce(sum(CASE WHEN kind='PAYOUT' THEN -amount ELSE amount END) FILTER(WHERE booked_at<?),0)::text opening,
            coalesce(sum(amount) FILTER(WHERE booked_at>=? AND kind<>'PAYOUT'),0)::text credits,
            coalesce(sum(amount) FILTER(WHERE booked_at>=? AND kind='PAYOUT'),0)::text debits,
            coalesce(sum(CASE WHEN kind='PAYOUT' THEN -amount ELSE amount END),0)::text closing,
            count(*) FILTER(WHERE booked_at>=?) AS count FROM movement WHERE kind<>'OPENING' AND booked_at<?
            """,
            start,
            start,
            start,
            start,
            end);
    var statuses = new TreeMap<String, String>();
    sql.query(
        "SELECT DISTINCT ON(ref) ref,(payload::jsonb)->>'status' state FROM bank_event WHERE"
            + " ((payload::jsonb)->>'bookedAt')::timestamptz<? ORDER BY ref,version DESC",
        (org.springframework.jdbc.core.RowCallbackHandler)
            r -> statuses.put(r.getString(1), r.getString(2)),
        end);
    totals.put("orders", statuses);
    totals.put("day", day.toString());
    totals.put("hash", Wire.digest(csv));
    totals.put("revision", Wire.digest(csv).substring(0, 16));
    return Map.of("csv", csv, "manifest", totals);
  }
}
