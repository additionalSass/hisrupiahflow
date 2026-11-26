package id.hisrupiahflow.bankrail;

import id.hisrupiahflow.core.*;
import id.hisrupiahflow.rail.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RailWorker {
  private final Store db;
  private final BankClient bank;
  private final Inbox inbox;

  public RailWorker(Store db, BankClient bank, Inbox inbox) {
    this.db = db;
    this.bank = bank;
    this.inbox = inbox;
  }

  @Scheduled(fixedDelay = 250)
  public void deliver() {
    UUID lease = UUID.randomUUID();
    var jobs =
        db.jdbc.queryForList(
            """
            UPDATE rail_job SET status='LEASED',lease=?,attempts=attempts+1,due=now()+interval '20 seconds'
            WHERE id=(SELECT id FROM rail_job WHERE status IN ('READY','LEASED') AND due<=now() ORDER BY due,id
            LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING id,payment_id,kind,attempts
            """,
            lease);
    if (jobs.isEmpty()) return;
    var job = jobs.getFirst();
    UUID ref = (UUID) job.get("payment_id");
    String kind = (String) job.get("kind");
    try {
      var p =
          db.transaction(
              () -> {
                var row = db.one("SELECT * FROM payment WHERE id=? FOR UPDATE", ref);
                if (kind.equals("SUBMIT") && row.get("state").equals("HELD"))
                  db.update(
                      "UPDATE payment SET state='SUBMITTED',updated_at=now() WHERE id=?", ref);
                return row;
              });
      String token = null;
      if (kind.equals("REFRESH")) {
        var facts = Wire.JSON.readValue(bank.exchange("/orders/" + ref, null), Wire.Fact[].class);
        db.transaction(
            () -> {
              for (var f : facts) inbox.record(f);
              return true;
            });
      } else if (kind.equals("REGISTER")
          || kind.equals("SUBMIT") && Set.of("HELD", "SUBMITTED").contains(p.get("state"))) {
        var order =
            new Wire.Order(
                ref,
                Store.id(p, "owner_id"),
                (String) p.get("kind"),
                Money.bankValue(((Number) p.get("amount")).longValue()),
                "IDR",
                Store.str(p, "beneficiary"),
                Store.str(p, "scenario"));
        token =
            Wire.field(
                Wire.object(
                    bank.exchange(kind.equals("REGISTER") ? "/top-up-orders" : "/payouts", order)),
                "token");
      } else if (kind.equals("PAY")) {
        bank.exchange(
            "/payments",
            Map.of("ref", ref, "owner", p.get("owner_id"), "token", p.get("bank_token")));
      } else if (kind.equals("RETURN")) bank.exchange("/orders/" + ref + "/return", Map.of());
      String finalToken = token;
      db.transaction(
          () -> {
            if (kind.equals("REGISTER") && finalToken != null)
              db.update("UPDATE payment SET bank_token=? WHERE id=?", finalToken, ref);
            db.update(
                "UPDATE rail_job SET status='DONE',lease=null,last_error=null WHERE id=? AND"
                    + " lease=?",
                job.get("id"),
                lease);
            return true;
          });
    } catch (RuntimeException e) {
      db.update(
          """
          UPDATE rail_job SET status=CASE WHEN attempts>=12 THEN 'FAILED' ELSE 'READY' END,
          due=now()+least(60,attempts*2)*interval '1 second',last_error=?,lease=null WHERE id=? AND lease=?
          """,
          e.getClass().getSimpleName(),
          job.get("id"),
          lease);
    }
  }

  @Scheduled(fixedDelay = 30000)
  public void pollUnknown() {
    db.update(
        "UPDATE payment SET state='EXPIRED',updated_at=now() WHERE id IN (SELECT id FROM payment"
            + " WHERE state='PREPARED' AND expires_at<=now() ORDER BY expires_at LIMIT 100 FOR"
            + " UPDATE SKIP LOCKED)");
    var refs =
        db.rows(
            """
            SELECT id FROM payment WHERE ((kind='PAYOUT' AND state='SUBMITTED') OR (kind='TOPUP' AND state='PENDING' AND bank_token IS NOT NULL))
            AND updated_at<now()-interval '30 seconds' ORDER BY updated_at LIMIT 100
            """);
    for (var r : refs) inbox.refresh(Store.id(r, "id"));
  }
}
