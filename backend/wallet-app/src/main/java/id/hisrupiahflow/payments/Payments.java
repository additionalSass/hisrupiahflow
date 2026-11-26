package id.hisrupiahflow.payments;

import id.hisrupiahflow.access.Otp;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.core.Commands.Result;
import id.hisrupiahflow.rail.*;
import id.hisrupiahflow.wallet.Wallets;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class Payments {
  private final Store db;
  private final Otp otp;
  private final boolean demo;

  public Payments(Store db, Otp otp, @Value("${hrf.demo-controls}") boolean demo) {
    this.db = db;
    this.otp = otp;
    this.demo = demo;
  }

  public Result create(UUID actor, String kind, Map<String, Object> b, UUID original) {
    UUID id = UUID.randomUUID(), recipient = null;
    String method = kind, token = null, beneficiary = null;
    String scenario = Objects.toString(b.get("scenario"), "NORMAL");
    if (!Set.of("NORMAL", "DUPLICATE", "LATE_PENDING", "FAIL", "DELAY").contains(scenario)
        || !demo && !scenario.equals("NORMAL"))
      throw new IllegalArgumentException("Invalid bank scenario.");
    long amount;
    if (kind.equals("REFUND")) {
      var p =
          db.one(
              "SELECT owner_id,amount::text FROM payment WHERE id=? AND kind='P2P' AND"
                  + " state='POSTED' AND recipient_id=?",
              original,
              actor);
      amount = Money.whole(p.get("amount"));
      recipient = Store.id(p, "owner_id");
    } else {
      if (!"IDR".equals(b.get("currency"))) throw new IllegalArgumentException("Use IDR.");
      try {
        amount = Money.whole(b.get("amount"));
      } catch (IllegalArgumentException e) {
        throw new Fault(422, "INVALID_AMOUNT", e.getMessage());
      }
    }
    if (amount > (kind.equals("TOPUP") ? Wallets.TOP_MAX : Wallets.OUT_MAX))
      throw new Fault(422, "PER_TRANSACTION_LIMIT", "Amount exceeds the operation limit.");
    if (kind.equals("P2P")) {
      var r =
          db.one(
              "SELECT recipient,method,qr_snapshot FROM resolution WHERE handle=? AND actor=? AND"
                  + " expires_at>now()",
              Wire.field(b, "handle"),
              actor);
      recipient = Store.id(r, "recipient");
      method = (String) r.get("method");
      token = (String) r.get("qr_snapshot");
    }
    if (kind.equals("PAYOUT")) {
      beneficiary = Wire.field(b, "beneficiary");
      if (!beneficiary.equals("OWN-MOCK-IDR"))
        throw new IllegalArgumentException("Unknown synthetic beneficiary.");
    }
    String state = kind.equals("TOPUP") ? "PENDING" : "PREPARED";
    db.update(
        """
        INSERT INTO payment(id,kind,owner_id,recipient_id,amount,method,state,original_id,qr_snapshot,beneficiary,scenario)
        VALUES(?,?,?,?,?,?,?,?,?,?,?)
        """,
        id,
        kind,
        actor,
        recipient,
        amount,
        method,
        state,
        original,
        token,
        beneficiary,
        scenario);
    if (kind.equals("TOPUP")) enqueue(id, "REGISTER");
    return Result.created(id, state);
  }

  public Result confirm(UUID actor, String binding, UUID id, String expectedKind) {
    var p =
        db.one(
            "SELECT *,expires_at>now() fresh FROM payment WHERE id=? AND owner_id=? AND kind=? FOR"
                + " UPDATE",
            id,
            actor,
            expectedKind);
    String state = Store.str(p, "state");
    if (!state.equals("PREPARED")) {
      if (Set.of("POSTED", "HELD", "SUBMITTED", "PAID").contains(state)) return receipt(id, state);
      throw Fault.conflict("STATE_CHANGED", "This intent is " + state + ".");
    }
    if (!Boolean.TRUE.equals(p.get("fresh")))
      return decline(id, "EXPIRED", "INTENT_EXPIRED", "Start a new payment.");
    UUID other = p.get("recipient_id") == null ? null : Store.id(p, "recipient_id");
    if (expectedKind.equals("REFUND")) {
      UUID original = Store.id(p, "original_id");
      db.call("SELECT id FROM payment WHERE id=? FOR UPDATE", original);
      if (db.count(
              "SELECT count(*) FROM payment WHERE original_id=? AND kind='REFUND' AND"
                  + " state='POSTED'",
              original)
          > 0)
        return decline(
            id, "DECLINED", "ALREADY_REFUNDED", "This payment has already been refunded.");
    }
    db.call("SELECT lock_wallets(?,?)", actor, other);
    if (p.get("qr_snapshot") != null
        && db.count(
                "SELECT count(*) FROM wallet WHERE id=? AND receive_token=?",
                other,
                p.get("qr_snapshot"))
            != 1) return decline(id, "DECLINED", "QR_ROTATED", "Resolve the recipient again.");
    long amount = ((Number) p.get("amount")).longValue();
    var today =
        db.jdbc.queryForObject("SELECT (now() AT TIME ZONE 'Asia/Jakarta')::date", LocalDate.class);
    db.update(
        "INSERT INTO limit_day(wallet_id,day) VALUES(?,?) ON CONFLICT DO NOTHING", actor, today);
    if (db.count("SELECT available FROM wallet_position WHERE wallet_id=?", actor) < amount)
      return decline(
          id,
          "DECLINED",
          "INSUFFICIENT_FUNDS",
          "Your available balance no longer covers this payment.");
    if (db.count("SELECT used+reserved FROM limit_day WHERE wallet_id=? AND day=?", actor, today)
        > Wallets.DAILY - amount)
      return decline(id, "DECLINED", "LIMIT_EXCEEDED", "Daily outgoing allowance exceeded.");
    if (!expectedKind.equals("P2P") || amount >= Wallets.STEP_UP) otp.consume(actor, binding, id);
    boolean payout = expectedKind.equals("PAYOUT");
    String effect = payout ? "HOLD" : expectedKind.equals("P2P") ? "TRANSFER" : "REFUND";
    db.call("SELECT post_effect(?,?)", id, effect);
    db.update(
        "UPDATE limit_day SET used=used+?,reserved=reserved+? WHERE wallet_id=? AND day=?",
        payout ? 0 : amount,
        payout ? amount : 0,
        actor,
        today);
    state = payout ? "HELD" : "POSTED";
    db.update(
        "UPDATE payment SET state=?,quota_date=?,updated_at=now() WHERE id=?", state, today, id);
    if (payout) enqueue(id, "SUBMIT");
    return receipt(id, state);
  }

  public Result cancel(UUID actor, UUID id) {
    var p = db.one("SELECT state FROM payment WHERE id=? AND owner_id=? FOR UPDATE", id, actor);
    String state = Store.str(p, "state");
    if (state.equals("PREPARED")) {
      setState(id, "CANCELLED");
      return receipt(id, "CANCELLED");
    }
    if (state.equals("HELD")) {
      settleHold(id, false);
      db.update("UPDATE rail_job SET status='DONE' WHERE payment_id=? AND kind='SUBMIT'", id);
      return receipt(id, "RELEASED");
    }
    throw Fault.conflict(
        "CANNOT_CANCEL", "The payment is already final or has been submitted to the bank.");
  }

  public void settleHold(UUID id, boolean success) {
    var p = db.one("SELECT owner_id,amount,quota_date FROM payment WHERE id=? FOR UPDATE", id);
    db.call("SELECT post_effect(?,?)", id, success ? "CAPTURE" : "RELEASE");
    long amount = ((Number) p.get("amount")).longValue();
    db.update(
        "UPDATE limit_day SET reserved=reserved-?,used=used+? WHERE wallet_id=? AND day=?::date",
        amount,
        success ? amount : 0,
        Store.id(p, "owner_id"),
        p.get("quota_date"));
    setState(id, success ? "PAID" : "RELEASED");
  }

  public void enqueue(UUID id, String kind) {
    db.update("INSERT INTO rail_job(payment_id,kind) VALUES(?,?) ON CONFLICT DO NOTHING", id, kind);
  }

  public void setState(UUID id, String state) {
    db.update("UPDATE payment SET state=?,updated_at=now() WHERE id=?", state, id);
  }

  private Result decline(UUID id, String state, String code, String msg) {
    setState(id, state);
    return Result.denied(code, msg);
  }

  private Result receipt(UUID id, String state) {
    return Result.ok(Map.of("id", id.toString(), "state", state));
  }
}
