package id.hisrupiahflow.access;

import id.hisrupiahflow.core.*;
import id.hisrupiahflow.rail.Wire;
import id.hisrupiahflow.wallet.Wallets;
import jakarta.servlet.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.*;
import org.springframework.stereotype.Service;

@Service
public class Otp {
  private final Store db;
  private final Identity identity;
  private final Wallets wallets;
  private final JavaMailSenderFacade mail;
  private final byte[] pepper;
  private final SecureRandom random = new SecureRandom();

  public Otp(
      Store db,
      Identity identity,
      Wallets wallets,
      org.springframework.mail.javamail.JavaMailSender sender,
      @Value("${hrf.pepper}") String secret) {
    this.db = db;
    this.identity = identity;
    this.wallets = wallets;
    this.pepper = secret.getBytes(StandardCharsets.UTF_8);
    this.mail = sender::send;
  }

  private interface JavaMailSenderFacade {
    void send(SimpleMailMessage message);
  }

  private String digest(UUID id, String code) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
      return HexFormat.of()
          .formatHex(mac.doFinal((id + "|" + code).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public Map<String, Object> issue(HttpSession session, Map<String, Object> body) {
    UUID actor = identity.subject(), id = UUID.randomUUID();
    String purpose = Wire.field(body, "purpose"), binding = identity.binding(session);
    UUID intent = "ACTION".equals(purpose) ? Store.id(body, "intent") : null;
    if (!Set.of("LOGIN", "ACTION").contains(purpose))
      throw new IllegalArgumentException("Invalid challenge purpose.");
    String detail;
    if (intent != null) {
      identity.user(session);
      var p =
          db.one(
              """
              SELECT p.kind,p.amount::text,coalesce(u.display_name,p.beneficiary,'') destination
              FROM payment p LEFT JOIN app_user u ON u.id=p.recipient_id WHERE p.id=? AND p.owner_id=? AND p.state='PREPARED'
              """,
              intent,
              actor);
      detail = p.get("kind") + " Rp" + p.get("amount") + " to " + p.get("destination");
    } else detail = "sign in to HisRupiahFlow";
    String code = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000));
    db.transaction(
        () -> {
          db.call("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", actor.toString());
          if (db.count(
                      "SELECT count(*) FROM otp_challenge WHERE actor=? AND"
                          + " created_at>now()-interval '10 minutes'",
                      actor)
                  >= 10
              || db.count(
                      "SELECT count(*) FROM otp_challenge WHERE actor=? AND session_binding=? AND"
                          + " purpose=? AND intent IS NOT DISTINCT FROM ? AND"
                          + " created_at>now()-interval '60 seconds'",
                      actor,
                      binding,
                      purpose,
                      intent)
                  > 0) throw new Fault(429, "OTP_RATE", "Wait before requesting another code.");
          db.update(
              "UPDATE otp_challenge SET consumed=true WHERE actor=? AND session_binding=? AND"
                  + " purpose=? AND intent IS NOT DISTINCT FROM ? AND NOT consumed",
              actor,
              binding,
              purpose,
              intent);
          db.update(
              "INSERT INTO otp_challenge(id,actor,session_binding,purpose,intent,digest,expires_at)"
                  + " VALUES(?,?,?,?,?,?,now()+interval '5 minutes')",
              id,
              actor,
              binding,
              purpose,
              intent,
              digest(id, code));
          return true;
        });
    var message = new SimpleMailMessage();
    message.setTo((String) identity.profile(actor).get("email"));
    message.setFrom("wallet@example.test");
    message.setSubject("HisRupiahFlow verification");
    message.setText(
        "Your code is "
            + code
            + ".\nAction: "
            + detail
            + "\nChallenge: "
            + id
            + "\nExpires in five minutes.");
    mail.send(message);
    return Map.of("id", id.toString(), "purpose", purpose);
  }

  public Map<String, Object> verify(HttpServletRequest req, UUID id, String code) {
    var session = req.getSession();
    UUID actor = identity.subject();
    String binding = identity.binding(session);
    String result =
        db.transaction(
            () -> {
              var row =
                  db.one(
                      "SELECT digest,purpose,attempts,consumed,verified,expires_at>now() fresh FROM"
                          + " otp_challenge WHERE id=? AND actor=? AND session_binding=? FOR"
                          + " UPDATE",
                      id,
                      actor,
                      binding);
              if (Boolean.TRUE.equals(row.get("consumed"))
                  || Boolean.TRUE.equals(row.get("verified"))
                  || !Boolean.TRUE.equals(row.get("fresh"))
                  || ((Number) row.get("attempts")).intValue() >= 5) return "";
              boolean valid =
                  code.matches("[0-9]{8}")
                      && MessageDigest.isEqual(
                          digest(id, code).getBytes(StandardCharsets.US_ASCII),
                          ((String) row.get("digest")).getBytes(StandardCharsets.US_ASCII));
              db.update(
                  "UPDATE otp_challenge SET attempts=attempts+1,verified=?,consumed=? WHERE id=?",
                  valid,
                  valid && "LOGIN".equals(row.get("purpose")),
                  id);
              return valid ? (String) row.get("purpose") : "";
            });
    if (result.isEmpty())
      throw new Fault(403, "INVALID_OTP", "The code is incorrect, used or expired.");
    if (result.equals("LOGIN")) {
      wallets.provision(actor);
      req.changeSessionId();
      session.setAttribute("hrf.verified", Instant.now().getEpochSecond());
    }
    return Map.of("verified", true);
  }

  public void consume(UUID actor, String binding, UUID intent) {
    if (db.update(
            "UPDATE otp_challenge SET consumed=true WHERE actor=? AND session_binding=? AND"
                + " intent=? AND verified AND NOT consumed AND expires_at>now()",
            actor,
            binding,
            intent)
        != 1)
      throw new Fault(
          403, "STEP_UP_REQUIRED", "Verify a fresh code for this amount and recipient.");
  }
}
