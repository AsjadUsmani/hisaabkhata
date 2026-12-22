package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.Journal.*;
import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.shared.Failure;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class ReplayTest {
  Event event(int seq, long amount) {
    return new Event(
        UUID.randomUUID(),
        seq,
        amount < 0 ? "YOU_GOT" : "YOU_GAVE",
        amount,
        LocalDate.of(2026, 1, seq),
        null,
        null,
        List.of());
  }

  @Test
  void surplusSettlesFutureCredit() {
    var receipt = event(1, -900);
    var first = event(2, 500);
    var second = event(3, 600);
    var view = replay(List.of(receipt, first, second));
    assertEquals(200, view.balance());
    assertEquals(Map.of(second.id(), 200L), view.remaining());
    assertEquals(
        Map.of(new Pair(receipt.id(), first.id()), 500L, new Pair(receipt.id(), second.id()), 400L),
        view.applied());
  }

  @Test
  void addingOnePaisaCannotWrapLong() {
    assertThrows(Failure.class, () -> replay(List.of(event(1, Long.MAX_VALUE), event(2, 1))));
  }
}
