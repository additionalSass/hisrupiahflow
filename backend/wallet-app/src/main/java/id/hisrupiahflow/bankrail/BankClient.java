package id.hisrupiahflow.bankrail;

import id.hisrupiahflow.core.Fault;
import id.hisrupiahflow.rail.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BankClient {
  private final HttpClient http;
  private final String base;

  public BankClient(
      @Value("${hrf.pki}") Path dir,
      @Value("${hrf.pki-password}") String pw,
      @Value("${hrf.bank-url}") String base)
      throws Exception {
    this.http = RailTls.client(RailTls.context(dir, "wallet", pw));
    this.base = base + "/bank/v1";
  }

  public String exchange(String route, Object data) {
    try {
      var response =
          RailTls.request(
              http,
              data == null ? "GET" : "POST",
              URI.create(base + route),
              "application/json",
              data == null ? null : Wire.json(data));
      if (response.statusCode() / 100 != 2)
        throw new Fault(
            503,
            "BANK_UNAVAILABLE",
            "Bank request is pending verification (HTTP " + response.statusCode() + ").");
      return response.body();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Fault(503, "BANK_UNAVAILABLE", "Bank call interrupted.");
    } catch (java.io.IOException e) {
      throw new Fault(503, "BANK_UNAVAILABLE", "Bank is temporarily unavailable.");
    }
  }

  public Map<String, Object> statement(LocalDate d) {
    return Wire.object(exchange("/statements/" + d, null));
  }
}
