package id.hisrupiahflow.payments;

import id.hisrupiahflow.core.Store;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class Views {
  private final Store db;

  public Views(Store db) {
    this.db = db;
  }

  private static final String FIELDS =
      """
      SELECT p.id,p.kind,p.state,p.amount::text,p.currency,p.method,p.created_at,p.updated_at,p.original_id,p.beneficiary,
      u.display_name sender,v.display_name recipient,right(w.number,4) sender_suffix,right(t.number,4) recipient_suffix,
      p.owner_id,p.recipient_id FROM payment p JOIN app_user u ON u.id=p.owner_id JOIN wallet w ON w.id=p.owner_id
      LEFT JOIN app_user v ON v.id=p.recipient_id LEFT JOIN wallet t ON t.id=p.recipient_id
      """;
  private static final String VISIBLE = "(p.owner_id=? OR (p.recipient_id=? AND p.state='POSTED'))";

  public Map<String, Object> receipt(UUID actor, UUID id, boolean admin) {
    var row =
        admin
            ? db.one(FIELDS + " WHERE p.id=?", id)
            : db.one(FIELDS + " WHERE p.id=? AND " + VISIBLE, id, actor, actor);
    row.put(
        "events", db.rows("SELECT state,at FROM state_event WHERE payment_id=? ORDER BY id", id));
    row.put(
        "linked",
        db.rows(
            "SELECT id,kind,state FROM payment WHERE original_id=? AND (state='POSTED' OR"
                + " owner_id=?)",
            id,
            actor));
    return row;
  }

  public List<Map<String, Object>> history(
      UUID actor, boolean admin, String cursor, String kind, String state, String direction) {
    var args = new ArrayList<Object>();
    StringBuilder where = new StringBuilder(" WHERE true ");
    if (!admin) {
      where.append(" AND ").append(VISIBLE);
      args.add(actor);
      args.add(actor);
    }
    if (kind != null && !kind.isBlank()) {
      where.append(" AND p.kind=?");
      args.add(kind);
    }
    if (state != null && !state.isBlank()) {
      where.append(" AND p.state=?");
      args.add(state);
    }
    if (!admin && direction != null && !direction.isBlank()) {
      String incoming = "(p.recipient_id=? OR (p.owner_id=? AND p.kind IN ('TOPUP','RETURN')))";
      where.append(" AND ").append(direction.equals("IN") ? incoming : "NOT " + incoming);
      args.add(actor);
      args.add(actor);
    }
    if (cursor != null && !cursor.isBlank()) {
      String[] parts = cursor.split("~", 2);
      if (parts.length != 2) throw new IllegalArgumentException("Invalid cursor.");
      where.append(" AND (p.created_at,p.id)<(?,?)");
      args.add(OffsetDateTime.parse(parts[0]));
      args.add(UUID.fromString(parts[1]));
    }
    return db.rows(
        FIELDS + where + " ORDER BY p.created_at DESC,p.id DESC LIMIT 50", args.toArray());
  }

  public List<Map<String, Object>> lines(UUID actor, UUID journal, boolean admin) {
    String sql =
        """
        SELECT j.id journal_id,j.payment_id,j.effect,j.at,a.purpose,a.wallet_id,l.side,l.amount::text,l.currency
        FROM journal_line l JOIN ledger_account a ON a.id=l.account_id JOIN journal j ON j.id=l.journal_id
        """;
    if (admin) return db.rows(sql + " WHERE j.id=? ORDER BY l.side DESC", journal);
    if(journal!=null)db.one("SELECT j.id FROM journal j JOIN journal_line l ON l.journal_id=j.id JOIN ledger_account a ON a.id=l.account_id WHERE j.id=? AND a.wallet_id=? LIMIT 1",journal,actor);
    return db.rows("""
        WITH page AS (SELECT DISTINCT j.at,j.id FROM journal j JOIN journal_line l ON l.journal_id=j.id
          JOIN ledger_account a ON a.id=l.account_id WHERE a.wallet_id=? AND
          (?::uuid IS NULL OR (j.at,j.id)<(SELECT at,id FROM journal WHERE id=?)) ORDER BY j.at DESC,j.id DESC LIMIT 100)
        """ +sql+ " JOIN page ON page.id=j.id WHERE a.wallet_id=? ORDER BY j.at DESC,j.id DESC,l.side",actor,journal,journal,actor);
  }
}
