package id.hisrupiahflow.rail;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

public final class Wire {
  public static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SecureRandom RANDOM = new SecureRandom();

  private Wire() {}

  public static String json(Object value) {
    return JSON.writeValueAsString(value);
  }

  public static Map<String, Object> object(String json) {
    return JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
  }

  public static String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String token() {
    byte[] bytes = new byte[24];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static String field(Map<String, Object> m, String name) {
    if (!(m.get(name) instanceof String s) || s.isBlank() || s.length() > 2048)
      throw new IllegalArgumentException("Invalid field " + name);
    return s;
  }

  public record Amount(String value, String currency) {}

  public record Order(
      @com.fasterxml.jackson.annotation.JsonProperty("partnerReferenceNo") UUID ref,
      UUID owner,
      String type,
      Amount amount,
      String beneficiary,
      String scenario) {
    public Order(
        UUID ref,
        UUID owner,
        String type,
        String value,
        String currency,
        String beneficiary,
        String scenario) {
      this(ref, owner, type, new Amount(value, currency), beneficiary, scenario);
    }

    public String value() {
      return amount.value();
    }

    public String currency() {
      return amount.currency();
    }
  }

  public record Fact(
      UUID ref,
      UUID owner,
      String type,
      String value,
      String currency,
      String status,
      int version,
      UUID eventId,
      UUID movement,
      UUID originalMovement,
      Instant bookedAt) {}

  public record Delivery(
      String issuer, String audience, String nonce, Instant dispatchedAt, Fact fact) {}
}
