package id.hisrupiahflow.access;

import id.hisrupiahflow.core.*;
import id.hisrupiahflow.rail.Wire;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
public class Identity {
  private final Store db;

  public Identity(Store db) {
    this.db = db;
  }

  public UUID subject() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !(auth.getPrincipal() instanceof OidcUser user))
      throw new Fault(401, "LOGIN_REQUIRED", "Sign in.");
    return UUID.fromString(user.getSubject());
  }

  public String binding(HttpSession session) {
    if (session.getAttribute("hrf.binding") == null)
      session.setAttribute("hrf.binding", Wire.token());
    return (String) session.getAttribute("hrf.binding");
  }

  public boolean ready(HttpSession s) {
    Object start = s.getAttribute("hrf.verified");
    if (!(start instanceof Long at)) return false;
    if (Instant.now().getEpochSecond() - at > 28800) {
      s.invalidate();
      throw new Fault(401, "SESSION_EXPIRED", "Sign in again.");
    }
    return true;
  }

  public UUID user(HttpSession s) {
    UUID id = subject();
    if (!ready(s)) throw new Fault(403, "LOGIN_OTP_REQUIRED", "Complete login verification.");
    return id;
  }

  public UUID admin(HttpSession s) {
    UUID id = user(s);
    if (db.count("SELECT count(*) FROM app_user WHERE id=? AND is_admin", id) == 0)
      throw new Fault(403, "ADMIN_REQUIRED", "Administrator access required.");
    return id;
  }

  public Map<String, Object> profile(UUID id) {
    return db.one("SELECT id,handle,display_name,email,is_admin FROM app_user WHERE id=?", id);
  }
}
