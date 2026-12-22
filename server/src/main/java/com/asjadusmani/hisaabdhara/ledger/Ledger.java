package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.Journal.*;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.shared.Failure;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}/accounts/{accountId}")
@Transactional
class Ledger {
  private final PostingService service;
  private final Statements statements;
  private final Book book;
  private final Scope scope;

  Ledger(PostingService service, Statements statements, Book book, Scope scope) {
    this.service = service;
    this.statements = statements;
    this.scope = scope;
    this.book = book;
  }

  @PostMapping("/entries")
  @ResponseStatus(HttpStatus.CREATED)
  Posting add(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Input input) {
    return service.post(scope.require(actor, businessId), accountId, key, null, null, input);
  }

  @PostMapping("/entries/{entryId}/reversals")
  @ResponseStatus(HttpStatus.CREATED)
  Posting reverse(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @PathVariable UUID entryId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Reason request) {
    return service.post(scope.require(actor, businessId), accountId, key, entryId, request, null);
  }

  @PostMapping("/entries/{entryId}/corrections")
  @ResponseStatus(HttpStatus.CREATED)
  Posting correct(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @PathVariable UUID entryId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Correction body) {
    return service.post(
        scope.require(actor, businessId),
        accountId,
        key,
        entryId,
        new Reason(body.reason(), body.replacement().entryDate()),
        body.replacement());
  }

  @GetMapping("/entries/{entryId}")
  Entry get(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @PathVariable UUID entryId) {
    var m = scope.require(actor, businessId);
    var row = book.find(m, accountId, false);
    return statements.get(m, accountId, row.sequence(), entryId);
  }

  @GetMapping("/statement")
  Statements.Page statement(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestParam(required = false) PeriodFilter.Preset preset,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam(defaultValue = "0") int cursor,
      @RequestParam(required = false) Long snapshot,
      @RequestParam(required = false) Mode mode,
      @RequestParam(required = false) UUID staffId) {
    var m = scope.require(actor, businessId);
    var row = book.find(m, accountId, false);
    if (snapshot != null && (snapshot < 0 || snapshot > row.sequence()))
      throw new Failure(400, "INVALID_INPUT");
    return statements.read(
        m.business(),
        accountId,
        snapshot == null ? row.sequence() : snapshot,
        PeriodFilter.of(preset, from, to, LocalDate.now(ZONE)),
        cursor,
        limit,
        mode,
        staffId);
  }
}
