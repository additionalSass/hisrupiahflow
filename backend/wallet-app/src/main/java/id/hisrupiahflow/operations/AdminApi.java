package id.hisrupiahflow.operations;

import id.hisrupiahflow.access.Identity;
import id.hisrupiahflow.bankrail.*;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.payments.*;
import id.hisrupiahflow.rail.Wire;
import id.hisrupiahflow.reconciliation.Reconcile;
import id.hisrupiahflow.wallet.Wallets;
import jakarta.servlet.http.HttpSession;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminApi {
  private final Store db;
  private final Identity auth;
  private final Views views;
  private final Reconcile recon;
  private final Inbox inbox;
  private final Payments payments;
  private final Wallets wallets;
  private final BankClient bank;
  private final boolean demo;

  public AdminApi(
      Store db,
      Identity auth,
      Views views,
      Reconcile recon,
      Inbox inbox,
      Payments payments,
      Wallets wallets,
      BankClient bank,
      @Value("${hrf.demo-controls}") boolean demo) {
    this.db = db;
    this.auth = auth;
    this.views = views;
    this.recon = recon;
    this.inbox = inbox;
    this.payments = payments;
    this.wallets = wallets;
    this.bank = bank;
    this.demo = demo;
  }

  @GetMapping("/wallets/{id}")
  Object wallet(HttpSession s, @PathVariable UUID id) {
    auth.admin(s);
    return wallets.balance(id);
  }

  @GetMapping("/transactions")
  Object all(HttpSession s, @RequestParam(required = false) String cursor) {
    return views.history(auth.admin(s), true, cursor, null, null, null);
  }

  @GetMapping("/transactions/{id}")
  Object one(HttpSession s, @PathVariable UUID id) {
    return views.receipt(auth.admin(s), id, true);
  }

  @GetMapping("/journals")
  Object journals(
      HttpSession s,
      @RequestParam(required = false) UUID payment,
      @RequestParam(required = false) UUID before) {
    auth.admin(s);
    return db.rows(
        """
        SELECT j.* FROM journal j WHERE (?::uuid IS NULL OR j.payment_id=?) AND
        (?::uuid IS NULL OR (j.at,j.id)<(SELECT at,id FROM journal WHERE id=?)) ORDER BY j.at DESC,j.id DESC LIMIT 100
        """,
        payment,
        payment,
        before,
        before);
  }

  @GetMapping("/journals/{id}")
  Object journal(HttpSession s, @PathVariable UUID id) {
    auth.admin(s);
    return views.lines(null, id, true);
  }

  @GetMapping("/disputes")
  Object disputes(HttpSession s) {
    auth.admin(s);
    return db.rows("SELECT * FROM dispute ORDER BY at DESC");
  }

  @GetMapping("/statements/{day}")
  Object statement(HttpSession s, @PathVariable LocalDate day) {
    auth.admin(s);
    return bank.statement(day);
  }

  @PostMapping("/statements")
  Object upload(HttpSession s, @RequestBody Map<String, Object> b) {
    UUID a = auth.admin(s);
    var result = recon.run(LocalDate.parse(Wire.field(b, "day")), b);
    audit(a, "UPLOAD", result.get("id").toString(), "Uploaded settlement evidence");
    return result;
  }

  @PostMapping("/reconciliation-runs")
  Object run(HttpSession s, @RequestBody Map<String, Object> b) {
    UUID a = auth.admin(s);
    var r = recon.run(LocalDate.parse(Wire.field(b, "day")), null);
    audit(a, "RECONCILE", r.get("id").toString(), "Bank export");
    return r;
  }

  @GetMapping("/reconciliation-runs")
  Object runs(HttpSession s) {
    auth.admin(s);
    return db.rows("SELECT id,day,revision,source,at FROM recon_run ORDER BY at DESC LIMIT 100");
  }

  @GetMapping("/reconciliation-runs/{id}")
  Object runDetail(HttpSession s, @PathVariable UUID id) {
    auth.admin(s);
    return recon.detail(id);
  }

  @GetMapping("/findings")
  Object findings(HttpSession s) {
    auth.admin(s);
    return db.rows("SELECT * FROM finding ORDER BY run_id,id");
  }

  @GetMapping("/health")
  Object health(HttpSession s) {
    auth.admin(s);
    return Map.of(
        "jobs",
        db.rows("SELECT status,count(*) FROM rail_job GROUP BY status"),
        "inbox",
        db.rows("SELECT status,count(*) FROM provider_inbox GROUP BY status"),
        "alerts",
        db.rows("SELECT ref,reason,at FROM discrepancy_event ORDER BY id DESC LIMIT 50"),
        "audit",
        db.rows("SELECT action,ref,reason,at FROM audit ORDER BY id DESC LIMIT 50"));
  }

  @PostMapping({"/disputes/{id}/review", "/findings/{id}/review"})
  Object review(
      jakarta.servlet.http.HttpServletRequest req,
      @PathVariable UUID id,
      @RequestBody Map<String, Object> b) {
    UUID a = auth.admin(req.getSession());
    String table = req.getRequestURI().contains("/findings/") ? "finding" : "dispute";
    String reason = Wire.field(b, "reason"), status = Wire.field(b, "status");
    if (!Set.of("IN_REVIEW", "RESOLVED").contains(status))
      throw new IllegalArgumentException("Unsupported review status.");
    return db.transaction(
        () -> {
          if (db.update(
                  "UPDATE " + table + " SET status=?,review=?,reviewer=? WHERE id=?",
                  status,
                  reason,
                  a,
                  id)
              != 1) throw new Fault(404, "NOT_FOUND", "Unknown case.");
          audit(a, "REVIEW_" + table, id.toString(), reason);
          return Map.of("status", status);
        });
  }

  @PostMapping("/provider-orders/{id}/refresh")
  Object refresh(HttpSession s, @PathVariable UUID id, @RequestBody Map<String, Object> b) {
    UUID a = auth.admin(s);
    return db.transaction(
        () -> {
          db.one("SELECT id FROM payment WHERE id=? AND kind IN ('TOPUP','PAYOUT')", id);
          inbox.refresh(id);
          audit(a, "REFRESH", id.toString(), Wire.field(b, "reason"));
          return Map.of("queued", true);
        });
  }

  @PostMapping("/provider-orders/{id}/return")
  Object returned(HttpSession s, @PathVariable UUID id, @RequestBody Map<String, Object> b) {
    UUID a = auth.admin(s);
    if (!demo) throw new Fault(403, "DEMO_DISABLED", "Demo controls disabled.");
    return db.transaction(
        () -> {
          db.one("SELECT id FROM payment WHERE id=? AND kind='PAYOUT' AND state='PAID'", id);
          payments.enqueue(id, "RETURN");
          audit(a, "BANK_RETURN", id.toString(), Wire.field(b, "reason"));
          return Map.of("queued", true);
        });
  }

  @PostMapping("/provider-orders/{id}/retry")
  Object retry(HttpSession s, @PathVariable UUID id, @RequestBody Map<String, Object> b) {
    UUID actor = auth.admin(s);
    return db.transaction(
        () -> {
          db.one("SELECT id FROM payment WHERE id=? AND kind IN ('TOPUP','PAYOUT') FOR UPDATE", id);
          int restored =
              db.update(
                  "UPDATE rail_job SET status='READY',due=now(),attempts=0,lease=null WHERE"
                      + " payment_id=? AND status='FAILED'",
                  id);
          audit(actor, "RETRY_BANK_COMMAND", id.toString(), Wire.field(b, "reason"));
          return Map.of("requeued", restored);
        });
  }

  private void audit(UUID actor, String action, String ref, String reason) {
    db.update(
        "INSERT INTO audit(actor,action,ref,reason) VALUES(?,?,?,?)", actor, action, ref, reason);
  }
}
