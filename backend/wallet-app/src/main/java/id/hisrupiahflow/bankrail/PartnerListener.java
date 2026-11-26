package id.hisrupiahflow.bankrail;

import com.sun.net.httpserver.*;
import id.hisrupiahflow.rail.*;
import jakarta.annotation.*;
import java.net.*;
import java.nio.file.*;
import java.security.cert.*;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PartnerListener {
  private final HttpsServer server;
  private final ExecutorService workers = Executors.newFixedThreadPool(3);

  public PartnerListener(
      Inbox inbox,
      @Value("${hrf.partner-port}") int port,
      @Value("${hrf.pki}") Path dir,
      @Value("${hrf.pki-password}") String pw)
      throws Exception {
    SSLContext ctx = RailTls.context(dir, "wallet", pw);
    RSAPublicKey signing;
    try (var in = Files.newInputStream(dir.resolve("bank-sign.crt"))) {
      signing =
          (RSAPublicKey)
              CertificateFactory.getInstance("X.509").generateCertificate(in).getPublicKey();
    }
    server = HttpsServer.create(new InetSocketAddress(port), 32);
    server.setHttpsConfigurator(
        new HttpsConfigurator(ctx) {
          public void configure(HttpsParameters p) {
            var params = ctx.getDefaultSSLParameters();
            params.setNeedClientAuth(true);
            p.setSSLParameters(params);
          }
        });
    server.createContext(
        "/partner/v1/notifications",
        exchange -> {
          int status = 200;
          try {
            var e = (HttpsExchange) exchange;
            if (!e.getRequestURI().getPath().equals("/partner/v1/notifications")
                || !e.getRequestMethod().equals("POST")) status = 404;
            else {
              RailTls.requirePeer(
                  (X509Certificate) e.getSSLSession().getPeerCertificates()[0], "bank");
              byte[] bytes = e.getRequestBody().readNBytes(32769);
              if (bytes.length > 32768) status = 413;
              else {
                String compact = new String(bytes, java.nio.charset.StandardCharsets.US_ASCII);
                var delivery = SignedDelivery.verify(compact, signing, Instant.now());
                inbox.accept(delivery, compact);
              }
            }
          } catch (org.springframework.dao.DataAccessException ex) {
            status = 503;
          } catch (Exception ex) {
            status = 401;
          }
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
    server.setExecutor(workers);
  }

  @PostConstruct
  public void start() {
    server.start();
  }

  @PreDestroy
  public void stop() {
    server.stop(0);
    workers.shutdownNow();
  }
}
