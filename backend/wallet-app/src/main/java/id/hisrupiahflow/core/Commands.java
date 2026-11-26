package id.hisrupiahflow.core;

import id.hisrupiahflow.rail.Wire;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.http.*;
import org.springframework.stereotype.Service;

@Service
public class Commands {
  public record Result(int status, Map<String, Object> body) {
    public static Result ok(Map<String, Object> data) {
      return new Result(200, data);
    }

    public static Result created(UUID id, String state) {
      return new Result(201, Map.of("id", id.toString(), "state", state));
    }

    public static Result denied(String code, String message) {
      return new Result(
          409,
          Map.of(
              "status",
              409,
              "code",
              code,
              "detail",
              message,
              "title",
              code,
              "type",
              "urn:hrf:" + code));
    }
  }

  private final Store db;

  public Commands(Store db) {
    this.db = db;
  }

  public ResponseEntity<?> run(
      UUID actor, String op, String key, Map<String, Object> fields, Supplier<Result> effect) {
    if (key == null || !key.matches("[a-zA-Z0-9._-]{8,100}"))
      throw new Fault(422, "IDEMPOTENCY_KEY", "Supply a stable Idempotency-Key.");
    String hash = Wire.digest(Wire.json(new TreeMap<>(fields)));
    Result result =
        retry(
            () ->
                db.transaction(
                    () -> {
                      boolean claimed =
                          db.update(
                                  "INSERT INTO command_key(actor,operation,key,digest)"
                                      + " VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                                  actor,
                                  op,
                                  key,
                                  hash)
                              == 1;
                      if (!claimed) {
                        var saved =
                            db.one(
                                "SELECT digest,status,result::text AS body FROM command_key WHERE"
                                    + " actor=? AND operation=? AND key=?",
                                actor,
                                op,
                                key);
                        if (!hash.equals(saved.get("digest")))
                          throw Fault.conflict(
                              "IDEMPOTENCY_CONFLICT", "The key belongs to a different command.");
                        return new Result(
                            ((Number) saved.get("status")).intValue(),
                            Wire.object((String) saved.get("body")));
                      }
                      var r = effect.get();
                      db.update(
                          "UPDATE command_key SET result=?::jsonb,status=? WHERE actor=? AND"
                              + " operation=? AND key=?",
                          Wire.json(r.body),
                          r.status,
                          actor,
                          op,
                          key);
                      return r;
                    }));
    var response =
        ResponseEntity.status(result.status)
            .contentType(
                result.status >= 400
                    ? MediaType.APPLICATION_PROBLEM_JSON
                    : MediaType.APPLICATION_JSON);
    if (result.status == 201 && result.body.containsKey("id"))
      response.location(java.net.URI.create("/api/v1/transactions/" + result.body.get("id")));
    return response.body(result.body);
  }

  private static <T> T retry(Supplier<T> unit) {
    for (int attempt = 1; ; attempt++) {
      try {
        return unit.get();
      } catch (org.springframework.dao.PessimisticLockingFailureException e) {
        if (attempt >= 3)
          throw new Fault(503, "RETRY_COMMAND", "Database contention. Retry using the same key.");
        try {
          Thread.sleep(java.util.concurrent.ThreadLocalRandom.current().nextLong(8, 35));
        } catch (InterruptedException x) {
          Thread.currentThread().interrupt();
          throw new Fault(503, "RETRY_COMMAND", "Retry using the same key.");
        }
      }
    }
  }
}
