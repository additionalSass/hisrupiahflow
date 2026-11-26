package id.hisrupiahflow.bank;

import id.hisrupiahflow.rail.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;

@RestController
@RequestMapping("/bank/v1")
public class BankApi {
  private final BankService bank;

  public BankApi(BankService bank) {
    this.bank = bank;
  }

  @PostMapping("/top-up-orders")
  Object top(@RequestBody Wire.Order order) {
    return bank.register(order, "TOPUP");
  }

  @PostMapping("/payouts")
  Object payout(@RequestBody Wire.Order order) {
    return bank.register(order, "PAYOUT");
  }

  @PostMapping("/payments")
  Object pay(@RequestBody Map<String, Object> b) {
    return bank.pay(
        UUID.fromString(Wire.field(b, "ref")),
        UUID.fromString(Wire.field(b, "owner")),
        Wire.field(b, "token"));
  }

  @GetMapping("/orders/{ref}")
  Object order(@PathVariable UUID ref) {
    return bank.facts(ref);
  }

  @PostMapping("/orders/{ref}/return")
  Object returned(@PathVariable UUID ref) {
    return bank.returned(ref);
  }

  @GetMapping("/accounts/{id}")
  Object account(@PathVariable UUID id) {
    return bank.balance(id);
  }

  @GetMapping("/statements/{day}")
  Object statement(@PathVariable LocalDate day) {
    return bank.statement(day);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
  Object invalid(IllegalArgumentException e) {
    return Map.of("detail", e.getMessage());
  }
}

@Component
class PartnerIdentity extends OncePerRequestFilter {
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws IOException, ServletException {
    var peers = (X509Certificate[]) req.getAttribute("jakarta.servlet.request.X509Certificate");
    try {
      if (peers == null || peers.length == 0) throw new java.security.cert.CertificateException();
      RailTls.requirePeer(peers[0], "wallet");
    } catch (java.security.GeneralSecurityException e) {
      res.sendError(403);
      return;
    }
    chain.doFilter(req, res);
  }
}
