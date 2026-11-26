package id.hisrupiahflow.bankrail;

import id.hisrupiahflow.core.Store;
import id.hisrupiahflow.payments.Payments;
import id.hisrupiahflow.rail.*;
import java.time.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Inbox {
  private final Store db;
  private final Payments payments;

  public Inbox(Store db, Payments payments) {
    this.db = db;
    this.payments = payments;
  }

  @Transactional
  public void accept(Wire.Delivery delivery, String signed) {
    String digest = Wire.digest(signed);
    if (db.update(
            "INSERT INTO delivery_nonce(nonce,digest) VALUES(?,?) ON CONFLICT DO NOTHING",
            delivery.nonce(),
            digest)
        == 0) {
      if (db.count(
              "SELECT count(*) FROM delivery_nonce WHERE nonce=? AND digest=?",
              delivery.nonce(),
              digest)
          == 0) incident(delivery.fact().ref(), "Conflicting delivery nonce");
      return;
    }
    record(delivery.fact());
  }

  public void record(Wire.Fact f) {
    String payload = Wire.json(f), digest = Wire.digest(payload);
    if (db.update(
                "INSERT INTO provider_inbox(event_id,payment_ref,digest,payload) VALUES(?,?,?,?) ON"
                    + " CONFLICT DO NOTHING",
                f.eventId(),
                f.ref(),
                digest,
                payload)
            == 0
        && db.count(
                "SELECT count(*) FROM provider_inbox WHERE event_id=? AND digest=?",
                f.eventId(),
                digest)
            == 0) incident(f.ref(), "Conflicting event identity");
  }

  private void incident(UUID ref, String message) {
    db.update("INSERT INTO discrepancy_event(ref,reason) VALUES(?,?)", ref.toString(), message);
  }

  @Scheduled(fixedDelay = 200)
  public void next() {
    db.transaction(
        () -> {
          var list =
              db.rows(
                  "SELECT event_id,payload,attempts FROM provider_inbox WHERE status='NEW' AND"
                      + " due<=now() ORDER BY received_at LIMIT 1 FOR UPDATE SKIP LOCKED");
          if (list.isEmpty()) return false;
          var row = list.getFirst();
          var f = Wire.JSON.readValue((String) row.get("payload"), Wire.Fact.class);
          String outcome = apply(f);
          if (outcome.equals("WAIT") && ((Number) row.get("attempts")).intValue() < 12) {
            db.update(
                "UPDATE provider_inbox SET attempts=attempts+1,due=now()+interval '2 seconds' WHERE"
                    + " event_id=?",
                f.eventId());
          } else {
            db.update(
                "UPDATE provider_inbox SET status=?,note=? WHERE event_id=?",
                outcome.equals("OK") ? "DONE" : "REVIEW",
                outcome,
                f.eventId());
            if (!outcome.equals("OK")) incident(f.ref(), outcome);
          }
          return true;
        });
  }

  private String apply(Wire.Fact f) {
    var rows = db.rows("SELECT * FROM payment WHERE id=? FOR UPDATE", f.ref());
    if (rows.isEmpty()) return "Unknown order";
    var p = rows.getFirst();
    long amount;
    try {
      amount = Money.bank(f.value(), f.currency());
    } catch (IllegalArgumentException e) {
      return "Currency or precision mismatch";
    }
    if (!f.owner().toString().equals(p.get("owner_id"))
        || !f.type().equals(p.get("kind"))
        || amount != ((Number) p.get("amount")).longValue())
      return "Order identity or amount mismatch";
    String state = (String) p.get("state");
    if (f.movement() != null)
      db.call("SELECT pg_advisory_xact_lock(hashtextextended(?,41))", f.movement().toString());
    if ("PENDING".equals(f.status()) && f.version() == 1) return "OK";
    boolean top = f.type().equals("TOPUP"), payout = f.type().equals("PAYOUT");
    if (!top && !payout) return "Unexpected rail type";
    if ("RETURNED".equals(f.status()) && f.version() == 3 && payout && f.movement() != null) {
      if (!state.equals("PAID")) {
        if (state.equals("SUBMITTED")) {
          refresh(f.ref());
          return "WAIT";
        }
        return "Return conflicts with local state";
      }
      if (!Objects.equals(String.valueOf(f.originalMovement()), p.get("external_movement")))
        return "Return references a different original movement";
      if (db.count(
              "SELECT count(*) FROM payment WHERE original_id=? AND kind='RETURN' AND"
                  + " external_movement=?",
              f.ref(),
              f.movement())
          == 1) return "OK";
      if (db.count("SELECT count(*) FROM payment WHERE original_id=? AND kind='RETURN'", f.ref())
          > 0) return "Conflicting return";
      UUID id = UUID.randomUUID();
      db.update(
          """
          INSERT INTO payment(id,kind,owner_id,amount,method,state,original_id,external_movement,booked_at)
          VALUES(?,'RETURN',?,?,'BANK','PENDING',?,?,?)
          """,
          id,
          f.owner(),
          amount,
          f.ref(),
          f.movement(),
          f.bookedAt().atOffset(ZoneOffset.UTC));
      db.call("SELECT post_effect(?,'RETURN')", id);
      payments.setState(id, "POSTED");
      return "OK";
    }
    boolean ok = f.status().equals("SETTLED");
    if (f.version() != 2 || !ok && !f.status().equals("FAILED") || ok != (f.movement() != null))
      return "Unexpected status or version";
    String wanted = top ? (ok ? "CREDITED" : "CLOSED_UNPAID") : (ok ? "PAID" : "RELEASED");
    if (wanted.equals(state))
      return !ok || Objects.equals(String.valueOf(f.movement()), p.get("external_movement"))
          ? "OK"
          : "Conflicting movement reference";
    if (!(top && state.equals("PENDING") || payout && state.equals("SUBMITTED")))
      return "Conflicting final state";
    if (ok) {
      if (db.count("SELECT count(*) FROM payment WHERE external_movement=?", f.movement()) != 0)
        return "Movement already belongs to another payment";
      db.update(
          "UPDATE payment SET external_movement=?,booked_at=? WHERE id=?",
          f.movement(),
          f.bookedAt().atOffset(ZoneOffset.UTC),
          f.ref());
    }
    if (top) {
      if (ok) db.call("SELECT post_effect(?,'CREDIT')", f.ref());
      payments.setState(f.ref(), wanted);
    } else payments.settleHold(f.ref(), ok);
    return "OK";
  }

  public void refresh(UUID ref) {
    db.update(
        """
        INSERT INTO rail_job(payment_id,kind) VALUES(?,'REFRESH') ON CONFLICT(payment_id,kind) DO UPDATE
        SET status='READY',due=now(),attempts=0 WHERE rail_job.status IN ('DONE','FAILED')
        """,
        ref);
  }
}
