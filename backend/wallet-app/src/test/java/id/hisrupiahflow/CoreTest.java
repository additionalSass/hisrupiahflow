package id.hisrupiahflow;

import static org.junit.jupiter.api.Assertions.*;

import id.hisrupiahflow.rail.*;
import java.security.*;
import java.security.interfaces.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class CoreTest {
  @Test
  void exactMoney() {
    assertEquals(10_000_000, Money.bank("10000000.00", "IDR"));
    assertEquals("10000000.00", Money.bankValue(10_000_000));
    for (var v : List.of("0", "-1", "1e2", "01", "1.0", "9223372036854775808"))
      assertThrows(IllegalArgumentException.class, () -> Money.whole(v));
    assertThrows(IllegalArgumentException.class, () -> Money.whole(1.0));
    assertThrows(IllegalArgumentException.class, () -> Money.bank("1000.01", "IDR"));
    assertThrows(IllegalArgumentException.class, () -> Money.bank("1000.00", "SGD"));
  }

  @Test
  void signedDeliveryAuthenticatesIdentityTimeAndContent() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    var bank = generator.generateKeyPair();
    var now = Instant.now();
    var f =
        new Wire.Fact(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "TOPUP",
            "5000.00",
            "IDR",
            "SETTLED",
            2,
            UUID.randomUUID(),
            UUID.randomUUID(),
            null,
            now.minusSeconds(3600));
    String signed = SignedDelivery.sign(f, (RSAPrivateKey) bank.getPrivate(), now);
    assertEquals(f, SignedDelivery.verify(signed, (RSAPublicKey) bank.getPublic(), now).fact());
    assertThrows(
        SecurityException.class,
        () -> SignedDelivery.verify(signed, (RSAPublicKey) bank.getPublic(), now.plusSeconds(301)));
    assertThrows(
        SecurityException.class,
        () ->
            SignedDelivery.verify(
                signed, (RSAPublicKey) generator.generateKeyPair().getPublic(), now));
  }
}
