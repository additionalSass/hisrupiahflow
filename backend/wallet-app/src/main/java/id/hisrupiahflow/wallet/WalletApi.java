package id.hisrupiahflow.wallet;

import id.hisrupiahflow.access.*;
import id.hisrupiahflow.bankrail.*;
import id.hisrupiahflow.core.*;
import id.hisrupiahflow.payments.*;
import id.hisrupiahflow.rail.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class WalletApi {
  private final Identity auth;
  private final Otp otp;
  private final Wallets wallets;
  private final Payments pay;
  private final Views views;
  private final Store db;
  private final Commands cmd;
  private final BankClient bank;
  private final ConcurrentHashMap<UUID, Window> lookups = new ConcurrentHashMap<>();

  private record Window(long minute, int count) {}

  public WalletApi(
      Identity auth,
      Otp otp,
      Wallets wallets,
      Payments pay,
      Views views,
      Store db,
      Commands cmd,
      BankClient bank) {
    this.auth = auth;
    this.otp = otp;
    this.wallets = wallets;
    this.pay = pay;
    this.views = views;
    this.db = db;
    this.cmd = cmd;
    this.bank = bank;
  }

  @GetMapping("/session")
  Object session(HttpSession s, CsrfToken csrf) {
    return Map.of(
        "user", auth.profile(auth.subject()), "verified", auth.ready(s), "csrf", csrf.getToken());
  }

  @GetMapping("/session/csrf")
  Object csrf(CsrfToken token) {
    return Map.of("csrf", token.getToken());
  }

  @PostMapping("/mfa/challenges")
  Object challenge(HttpSession s, @RequestBody Map<String, Object> b) {
    return otp.issue(s, b);
  }

  @PostMapping("/mfa/challenges/{id}/verify")
  Object verify(HttpServletRequest req, @PathVariable UUID id, @RequestBody Map<String, Object> b) {
    return otp.verify(req, id, Wire.field(b, "code"));
  }

  @GetMapping("/me/wallet")
  Object wallet(HttpSession s) {
    return wallets.balance(auth.user(s));
  }

  @GetMapping("/me/receive-qr")
  Object receive(HttpSession s) {
    return Map.of("payload", wallets.receive(auth.user(s)));
  }

  @GetMapping(value = "/me/receive-qr.png", produces = "image/png")
  byte[] qr(HttpSession s) {
    return Qr.png(wallets.receive(auth.user(s)));
  }

  @PostMapping("/me/receive-qr/rotate")
  Object rotate(HttpSession s) {
    UUID id = auth.user(s);
    wallets.rotate(id);
    return Map.of("payload", wallets.receive(id));
  }

  @PostMapping("/recipients/resolve")
  Object resolve(HttpSession s, @RequestBody Map<String, Object> b) {
    UUID actor = auth.user(s);
    long now = Instant.now().getEpochSecond() / 60;
    if (lookups.compute(
                actor, (k, v) -> new Window(now, v != null && v.minute == now ? v.count + 1 : 1))
            .count
        > 40) throw new Fault(429, "LOOKUP_RATE", "Too many lookups.");
    return wallets.resolve(actor, b);
  }

  @GetMapping("/me/activity")
  Object activity(
      HttpSession s,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false) String kind,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String direction) {
    return views.history(auth.user(s), false, cursor, kind, state, direction);
  }

  @GetMapping("/me/ledger-lines")
  Object lines(HttpSession s,@RequestParam(required=false) UUID before) {
    return views.lines(auth.user(s), before, false);
  }

  @GetMapping("/me/recent-recipients")
  Object recent(HttpSession s) {
    return db.rows(
        """
        SELECT w.number,u.display_name,max(p.created_at) last_paid FROM payment p JOIN wallet w ON w.id=p.recipient_id JOIN app_user u ON u.id=w.id
        WHERE p.owner_id=? AND p.kind='P2P' AND p.state='POSTED' GROUP BY w.id,u.display_name ORDER BY last_paid DESC LIMIT 8
        """,
        auth.user(s));
  }

  @GetMapping({
    "/transactions/{id}",
    "/transactions/{id}/receipt",
    "/transfer-intents/{id}",
    "/payouts/{id}",
    "/top-ups/{id}"
  })
  Object receipt(HttpSession s, @PathVariable UUID id) {
    return views.receipt(auth.user(s), id, false);
  }

  @PostMapping({"/transfer-intents", "/payout-intents", "/top-ups"})
  Object create(
      HttpServletRequest req,
      @RequestBody Map<String, Object> b,
      @RequestHeader("Idempotency-Key") String key) {
    UUID actor = auth.user(req.getSession());
    String path = req.getRequestURI();
    String kind =
        path.endsWith("top-ups") ? "TOPUP" : path.endsWith("payout-intents") ? "PAYOUT" : "P2P";
    return cmd.run(actor, "create-" + kind, key, b, () -> pay.create(actor, kind, b, null));
  }

  @PostMapping("/transfers/{id}/refund-intents")
  Object refund(
      HttpSession s, @PathVariable UUID id, @RequestHeader("Idempotency-Key") String key) {
    UUID actor = auth.user(s);
    return cmd.run(
        actor,
        "refund",
        key,
        Map.of("original", id),
        () -> pay.create(actor, "REFUND", Map.of(), id));
  }

  @PostMapping({
    "/transfer-intents/{id}/confirm",
    "/payout-intents/{id}/confirm",
    "/refund-intents/{id}/confirm"
  })
  Object confirm(
      HttpServletRequest req, @PathVariable UUID id, @RequestHeader("Idempotency-Key") String key) {
    var s = req.getSession();
    UUID actor = auth.user(s);
    String path = req.getRequestURI();
    String kind =
        path.contains("/payout-intents/")
            ? "PAYOUT"
            : path.contains("/refund-intents/") ? "REFUND" : "P2P";
    return cmd.run(
        actor,
        "confirm-" + kind,
        key,
        Map.of("id", id),
        () -> pay.confirm(actor, auth.binding(s), id, kind));
  }

  @PostMapping({"/transfer-intents/{id}/cancel", "/payouts/{id}/cancel"})
  Object cancel(
      HttpSession s, @PathVariable UUID id, @RequestHeader("Idempotency-Key") String key) {
    UUID actor = auth.user(s);
    return cmd.run(actor, "cancel", key, Map.of("id", id), () -> pay.cancel(actor, id));
  }

  private String topQr(UUID actor, UUID ref) {
    var row =
        db.one(
            "SELECT bank_token,amount::text,state FROM payment WHERE id=? AND owner_id=? AND"
                + " kind='TOPUP'",
            ref,
            actor);
    if (row.get("bank_token") == null || !row.get("state").equals("PENDING"))
      throw Fault.conflict("QR_UNAVAILABLE", "Bank QR is pending or the order is closed.");
    return "HRF1:T:" + row.get("bank_token") + ":IDR:" + row.get("amount");
  }

  @GetMapping("/top-ups/{id}/qr")
  Object topPayload(HttpSession s, @PathVariable UUID id) {
    return Map.of("payload", topQr(auth.user(s), id));
  }

  @GetMapping(value = "/top-ups/{id}/qr.png", produces = "image/png")
  byte[] topImage(HttpSession s, @PathVariable UUID id) {
    return Qr.png(topQr(auth.user(s), id));
  }

  @GetMapping("/demo/bank-account")
  Object bankBalance(HttpSession s) {
    return Wire.object(bank.exchange("/accounts/" + auth.user(s), null));
  }

  @GetMapping("/mock-beneficiaries")
  Object beneficiaries(HttpSession s) {
    auth.user(s);
    return List.of(Map.of("id", "OWN-MOCK-IDR", "name", "My Mock Bank account"));
  }

  @PostMapping("/demo/bank-payments")
  Object bankPay(
      HttpSession s,
      @RequestBody Map<String, Object> b,
      @RequestHeader("Idempotency-Key") String key) {
    UUID actor = auth.user(s);
    return cmd.run(
        actor,
        "bank-pay",
        key,
        b,
        () -> {
          String payload = Wire.field(b, "qr");
          String[] parts = payload.split(":", -1);
          if (parts.length != 5
              || !parts[0].equals("HRF1")
              || !parts[1].equals("T")
              || !parts[3].equals("IDR"))
            throw new IllegalArgumentException("Expected a Mock Bank top-up QR.");
          var r =
              db.one(
                  "SELECT id FROM payment WHERE owner_id=? AND bank_token=? AND kind='TOPUP' AND"
                      + " state='PENDING'",
                  actor,
                  parts[2]);
          UUID ref = Store.id(r, "id");
          if (!topQr(actor, ref).equals(payload))
            throw new IllegalArgumentException("QR amount differs from the bank order.");
          pay.enqueue(ref, "PAY");
          return new Commands.Result(202, Map.of("id", ref.toString(), "state", "PENDING"));
        });
  }

  @PostMapping("/transactions/{id}/disputes")
  Object dispute(HttpSession s, @PathVariable UUID id, @RequestBody Map<String, Object> b) {
    UUID actor = auth.user(s);
    views.receipt(actor, id, false);
    String reason = Wire.field(b, "reason");
    return db.one("SELECT id FROM new_dispute(?,?,?)", id, actor, reason);
  }

  @GetMapping("/transactions/{id}/disputes")
  Object disputes(HttpSession s, @PathVariable UUID id) {
    UUID actor = auth.user(s);
    views.receipt(actor, id, false);
    return db.rows(
        "SELECT id,reason,status,at FROM dispute WHERE payment_id=? AND reporter=? ORDER BY at",
        id,
        actor);
  }
}
