package id.hisrupiahflow.rail;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.time.Duration;
import javax.net.ssl.*;

public final class RailTls {
  private RailTls() {}

  public static KeyStore store(Path path, String password)
      throws GeneralSecurityException, IOException {
    KeyStore ks = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(path)) {
      ks.load(in, password.toCharArray());
    }
    return ks;
  }

  public static SSLContext context(Path dir, String identity, String password)
      throws GeneralSecurityException, IOException {
    KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    km.init(store(dir.resolve(identity + ".p12"), password), password.toCharArray());
    TrustManagerFactory tm =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tm.init(store(dir.resolve("trust.p12"), password));
    SSLContext ctx = SSLContext.getInstance("TLS");
    ctx.init(km.getKeyManagers(), tm.getTrustManagers(), null);
    return ctx;
  }

  public static void requirePeer(X509Certificate peer, String name)
      throws GeneralSecurityException {
    var names = peer.getSubjectAlternativeNames();
    if (names != null
        && names.stream()
            .anyMatch(n -> Integer.valueOf(2).equals(n.get(0)) && name.equals(n.get(1)))) return;
    throw new CertificateException("Unexpected partner identity");
  }

  public static HttpClient client(SSLContext tls) {
    return HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(3)).build();
  }

  public static HttpResponse<String> request(
      HttpClient http, String method, URI uri, String contentType, String body)
      throws IOException, InterruptedException {
    HttpRequest.Builder req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6));
    if (body == null) req.GET();
    else
      req.header("Content-Type", contentType)
          .method(method, HttpRequest.BodyPublishers.ofString(body));
    return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
  }
}
