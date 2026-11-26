package id.hisrupiahflow.bank;

import id.hisrupiahflow.rail.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class BankDelivery {
  private final org.springframework.jdbc.core.JdbcTemplate sql;
  private final BankService bank;
  private final TransactionTemplate tx;
  private final HttpClient http;
  private final RSAPrivateKey signer;
  private final URI url;

  public BankDelivery(
      BankService bank,
      org.springframework.jdbc.core.JdbcTemplate sql,
      TransactionTemplate tx,
      @Value("${hrf.pki}") Path dir,
      @Value("${hrf.password}") String pw,
      @Value("${hrf.callback}") URI url)
      throws Exception {
    this.bank = bank;
    this.sql = sql;
    this.tx = tx;
    this.url = url;
    http = RailTls.client(RailTls.context(dir, "bank", pw));
    signer =
        (RSAPrivateKey)
            RailTls.store(dir.resolve("bank-sign.p12"), pw).getKey("bank-sign", pw.toCharArray());
  }

  @Scheduled(fixedDelay = 750)
  public void settle() {
    bank.tick();
  }

  @Scheduled(fixedDelay = 250)
  public void send() {
    UUID lease = UUID.randomUUID();
    var messages =
        tx.execute(
            s ->
                sql.queryForList(
                    """
                    UPDATE bank_event SET lease=?,due=now()+interval '20 seconds',attempts=attempts+1 WHERE id=(
                    SELECT id FROM bank_event WHERE NOT done AND attempts<15 AND due<=now() ORDER BY due LIMIT 1 FOR UPDATE SKIP LOCKED)
                    RETURNING id,payload
                    """,
                    lease));
    if (messages == null || messages.isEmpty()) return;
    var m = messages.getFirst();
    try {
      String signed =
          SignedDelivery.sign(
              Wire.JSON.readValue((String) m.get("payload"), Wire.Fact.class),
              signer,
              Instant.now());
      var res = RailTls.request(http, "POST", url, "application/jose", signed);
      if (res.statusCode() / 100 != 2)
        throw new java.io.IOException("Callback status " + res.statusCode());
      sql.update(
          "UPDATE bank_event SET"
              + " deliveries=deliveries+1,done=(deliveries+1>=required),due=now(),lease=null WHERE"
              + " id=? AND lease=?",
          m.get("id"),
          lease);
    } catch (Exception e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      sql.update(
          "UPDATE bank_event SET due=now()+least(60,attempts*2)*interval '1 second',lease=null"
              + " WHERE id=? AND lease=?",
          m.get("id"),
          lease);
    }
  }
}
