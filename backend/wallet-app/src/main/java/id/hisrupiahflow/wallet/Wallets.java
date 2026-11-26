package id.hisrupiahflow.wallet;

import id.hisrupiahflow.core.*;
import id.hisrupiahflow.rail.Wire;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class Wallets {
  public static final long DAILY = 10_000_000L,
      OUT_MAX = 5_000_000L,
      TOP_MAX = 10_000_000L,
      STEP_UP = 2_000_000L;
  private final Store db;
  private final SecureRandom random = new SecureRandom();

  public Wallets(Store db) {
    this.db = db;
  }

  public void provision(UUID id) {
    for (int attempt = 0; attempt < 5; attempt++) {
      String number = "71" + String.format(Locale.ROOT, "%010d", random.nextLong(10_000_000_000L));
      try {
        db.call("SELECT open_wallet(?,?,?)", id, number, Wire.token());
        return;
      } catch (DuplicateKeyException e) {
        if (attempt == 4) throw e;
      }
    }
  }

  public Map<String, Object> balance(UUID id) {
    return db.one(
        """
        SELECT w.id,w.number,u.display_name,p.available::text,p.held::text,(p.available::numeric+p.held)::text total,
        (? - coalesce(l.used,0)-coalesce(l.reserved,0))::text remaining_daily,'IDR' currency
        FROM wallet w JOIN app_user u ON u.id=w.id JOIN wallet_position p ON p.wallet_id=w.id
        LEFT JOIN limit_day l ON l.wallet_id=w.id AND l.day=(now() AT TIME ZONE 'Asia/Jakarta')::date WHERE w.id=?
        """,
        DAILY,
        id);
  }

  public String receive(UUID id) {
    return "HRF1:R:"
        + db.one("SELECT receive_token FROM wallet WHERE id=?", id).get("receive_token");
  }

  public Map<String, Object> resolve(UUID actor, Map<String, Object> input) {
    boolean qr = input.containsKey("qr");
    if (qr == input.containsKey("number"))
      throw new IllegalArgumentException("Provide one wallet number or receive QR.");
    String value = Wire.field(input, qr ? "qr" : "number");
    if (qr && !value.matches("HRF1:R:[A-Za-z0-9_-]{32}") || !qr && !value.matches("71[0-9]{10}"))
      throw new IllegalArgumentException("Invalid recipient format.");
    var row =
        db.one(
            "SELECT w.id,u.display_name,right(w.number,4) suffix FROM wallet w JOIN app_user u ON"
                + " u.id=w.id WHERE "
                + (qr ? "w.receive_token" : "w.number")
                + "=?",
            qr ? value.substring(7) : value);
    UUID recipient = Store.id(row, "id");
    if (recipient.equals(actor)) throw new IllegalArgumentException("Choose another wallet.");
    String handle = Wire.token();
    db.update(
        "INSERT INTO resolution VALUES(?,?,?,?,?,now()+interval '10 minutes')",
        handle,
        actor,
        recipient,
        qr ? "RECEIVE_QR" : "ACCOUNT_NUMBER",
        qr ? value.substring(7) : null);
    return Map.of(
        "handle", handle, "display_name", row.get("display_name"), "suffix", row.get("suffix"));
  }

  public void rotate(UUID id) {
    db.update("UPDATE wallet SET receive_token=? WHERE id=?", Wire.token(), id);
  }
}
