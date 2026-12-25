package com.asjadusmani.hisaabdhara.ledger;

import com.asjadusmani.hisaabdhara.customer.Book.Balance;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;

public final class Journal {
  private Journal() {}

  public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

  public enum Type {
    YOU_GAVE,
    YOU_GOT,
    BOUGHT_ON_CREDIT,
    YOU_PAID,
    OPENING,
    DISCOUNT,
    WRITE_OFF
  }

  public enum Mode {
    CASH,
    UPI,
    BANK,
    CHEQUE,
    OTHER
  }

  public enum Direction {
    DUE,
    ADVANCE
  }

  public enum Method {
    FIFO,
    MANUAL
  }

  public record Line(@NotNull UUID dueEntryId, @NotBlank String amountPaise) {}

  public record Input(
      @NotNull Type type,
      @NotBlank String amountPaise,
      @NotNull LocalDate entryDate,
      Direction openingDirection,
      LocalDate dueDate,
      Mode paymentMode,
      @Size(max = 2000) String note,
      @Size(max = 150) String reference,
      Method allocationMode,
      @Size(max = 100) List<@Valid @NotNull Line> allocations,
      Boolean acknowledgeLimitWarning) {}

  public record Reason(@NotBlank @Size(max = 500) String reason, LocalDate entryDate) {}

  public record Correction(
      @NotBlank @Size(max = 500) String reason, @Valid @NotNull Input replacement) {}

  record Details(String note, String reference, String reason, List<Line> allocations) {}

  record Event(
      UUID id,
      long sequence,
      String type,
      long delta,
      LocalDate date,
      LocalDate due,
      UUID original,
      List<Line> manual) {}

  public record Entry(
      UUID id,
      UUID accountId,
      UUID postingId,
      String sequence,
      String type,
      String deltaPaise,
      LocalDate entryDate,
      Instant createdAt,
      String actor,
      UUID originalEntryId,
      String reason,
      LocalDate dueDate,
      String paymentMode,
      String note,
      String reference,
      String runningBalancePaise,
      boolean reversed,
      boolean managedReceipt) {}

  public record Allocation(
      UUID settlementEntryId, UUID dueEntryId, String amountPaise, String action) {}

  public record Posting(
      UUID id,
      List<Entry> entries,
      List<Allocation> allocations,
      Balance balance,
      String advancePaise,
      String appliedPaise) {}

  record Pair(UUID payment, UUID due) {}

  record Projection(
      long balance, LocalDate oldestDue, Map<Pair, Long> applied, Map<UUID, Long> remaining) {}

  static Failure invalid() {
    return new Failure(422, "INVALID_ENTRY");
  }

  /** Replay in effective date order. A receipt may include an advance that settles later credit. */
  static Projection replay(List<Event> ordered) {
    Set<UUID> removed = new HashSet<>();
    long balance = 0;
    for (Event e : ordered) {
      balance = Paise.add(balance, e.delta());
      if (e.original() != null) removed.add(e.original());
    }
    Map<UUID, Long> open = new LinkedHashMap<>();
    Map<UUID, LocalDate> dueDates = new HashMap<>();
    List<Event> payments = new ArrayList<>();
    for (Event e : ordered) {
      if (e.original() != null || removed.contains(e.id())) continue;
      if (e.delta() > 0) {
        open.put(e.id(), e.delta());
        if (e.due() != null) dueDates.put(e.id(), e.due());
      } else payments.add(e);
    }
    var amounts = new LinkedHashMap<Pair, Long>();
    for (Event e : payments) {
      long left = -e.delta();
      Set<UUID> seen = new HashSet<>();
      for (Line line : e.manual()) {
        long requested = Paise.of(line.amountPaise(), true);
        UUID id = line.dueEntryId();
        if (!seen.add(id) || requested > left || requested > open.getOrDefault(id, 0L))
          throw new Failure(409, "ALLOCATION_CONFLICT");
        amounts.put(new Pair(e.id(), id), requested);
        left -= requested;
        if (open.get(id) == requested) open.remove(id);
        else open.put(id, open.get(id) - requested);
      }
      var dues = open.entrySet().iterator();
      while (left > 0 && dues.hasNext()) {
        var due = dues.next();
        long value = Math.min(left, due.getValue());
        amounts.merge(new Pair(e.id(), due.getKey()), value, Paise::add);
        left -= value;
        if (value == due.getValue()) dues.remove();
        else due.setValue(due.getValue() - value);
      }
    }
    LocalDate oldest =
        open.keySet().stream()
            .map(dueDates::get)
            .filter(Objects::nonNull)
            .min(LocalDate::compareTo)
            .orElse(null);
    return new Projection(balance, oldest, amounts, open);
  }
}
