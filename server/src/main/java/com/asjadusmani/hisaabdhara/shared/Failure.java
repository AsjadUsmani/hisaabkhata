package com.asjadusmani.hisaabdhara.shared;

import java.util.UUID;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

public final class Failure extends RuntimeException {
  public final int status;

  public Failure(int status, String code) {
    super(code);
    this.status = status;
  }

  public static Failure hidden() {
    return new Failure(404, "NOT_FOUND");
  }

  public static Failure denied() {
    return new Failure(403, "FORBIDDEN");
  }

  public static Failure auth() {
    return new Failure(401, "SIGN_IN_REQUIRED");
  }

  public static ProblemDetail problem(int status, String code) {
    var detail = ProblemDetail.forStatus(status);
    detail.setProperty("code", code);
    detail.setProperty("traceId", UUID.randomUUID().toString());
    return detail;
  }
}

@org.springframework.core.annotation.Order(-100)
@RestControllerAdvice
class Errors {
  @ExceptionHandler(Failure.class)
  ResponseEntity<ProblemDetail> failure(Failure e) {
    var response = ResponseEntity.status(e.status);
    if (e.status == 429) response.header("Retry-After", "60");
    return response.body(Failure.problem(e.status, e.getMessage()));
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    HttpMessageNotReadableException.class,
    ServletRequestBindingException.class,
    MethodArgumentTypeMismatchException.class
  })
  ProblemDetail invalid() {
    return Failure.problem(400, "INVALID_INPUT");
  }

  @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
  ProblemDetail duplicate() {
    return Failure.problem(409, "DUPLICATE");
  }

  @ExceptionHandler(org.springframework.dao.DataAccessException.class)
  ProblemDetail unavailable() {
    return Failure.problem(503, "TEMPORARILY_UNAVAILABLE");
  }
}
