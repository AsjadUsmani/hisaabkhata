package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.PeriodFilter.Preset.*;
import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.shared.Failure;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PeriodFilterTest {
  @Test
  void financialYearRollsOverOnFirstApril() {
    var end = LocalDate.of(2026, 3, 31);
    var start = end.plusDays(1);
    assertEquals(LocalDate.of(2025, 4, 1), PeriodFilter.of(FINANCIAL_YEAR, null, null, end).from());
    assertEquals(start, PeriodFilter.of(FINANCIAL_YEAR, null, null, start).from());
    assertEquals(start.minusDays(6), PeriodFilter.of(LAST_7_DAYS, null, null, start).from());
  }

  @Test
  void previousMonthIncludesLeapDayAndBadRangesAreRejected() {
    var march = LocalDate.of(2024, 3, 1);
    assertEquals(
        new PeriodFilter(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29)),
        PeriodFilter.of(LAST_MONTH, null, null, march));
    assertThrows(Failure.class, () -> PeriodFilter.of(CUSTOM, march, march.minusDays(1), march));
    assertThrows(Failure.class, () -> PeriodFilter.of(TODAY, march, march, march));
  }
}
