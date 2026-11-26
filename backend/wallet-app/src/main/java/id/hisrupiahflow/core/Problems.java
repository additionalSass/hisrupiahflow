package id.hisrupiahflow.core;

import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class Problems {
  @ExceptionHandler(Fault.class)
  public ResponseEntity<?> fault(Fault f) {
    return response(f.status, f.code, f.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<?> invalid(IllegalArgumentException e) {
    return response(422, "INVALID_INPUT", e.getMessage());
  }

  public static ResponseEntity<?> response(int status, String code, String detail) {
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(
            Map.of(
                "type",
                "urn:hrf:" + code,
                "title",
                code,
                "status",
                status,
                "code",
                code,
                "detail",
                detail,
                "correlationId",
                UUID.randomUUID().toString()));
  }
}
