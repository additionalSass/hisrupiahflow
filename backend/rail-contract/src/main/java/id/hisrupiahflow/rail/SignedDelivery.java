package id.hisrupiahflow.rail;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import java.security.interfaces.*;
import java.time.*;
import java.util.*;

public final class SignedDelivery {
  private SignedDelivery() {}

  public static String sign(Wire.Fact fact, RSAPrivateKey key, Instant now) throws JOSEException {
    var payload = new Wire.Delivery("hrf-bank", "hrf-wallet", Wire.token(), now, fact);
    var jws =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.PS256).keyID("bank-v1").build(),
            new Payload(Wire.json(payload)));
    jws.sign(new RSASSASigner(key));
    return jws.serialize();
  }

  public static Wire.Delivery verify(String compact, RSAPublicKey key, Instant now)
      throws Exception {
    var jws = JWSObject.parse(compact);
    if (!JWSAlgorithm.PS256.equals(jws.getHeader().getAlgorithm())
        || !"bank-v1".equals(jws.getHeader().getKeyID())
        || !jws.verify(new RSASSAVerifier(key))) throw new SecurityException("Invalid signature");
    var message = Wire.JSON.readValue(jws.getPayload().toString(), Wire.Delivery.class);
    if (!"hrf-bank".equals(message.issuer())
        || !"hrf-wallet".equals(message.audience())
        || message.nonce() == null
        || !message.nonce().matches("[A-Za-z0-9_-]{16,128}")
        || message.fact() == null
        || Duration.between(message.dispatchedAt(), now).abs().compareTo(Duration.ofMinutes(5)) > 0)
      throw new SecurityException("Invalid delivery envelope");
    var f = message.fact();
    if (f.ref() == null
        || f.owner() == null
        || f.eventId() == null
        || f.type() == null
        || f.status() == null
        || f.bookedAt() == null) throw new SecurityException("Incomplete signed event");
    return message;
  }
}
