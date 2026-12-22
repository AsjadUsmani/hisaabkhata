package com.asjadusmani.hisaabdhara.ledger;

import com.asjadusmani.hisaabdhara.shared.Failure;
import java.time.LocalDate;

public record PeriodFilter(LocalDate from, LocalDate to) {
  public enum Preset {
    TODAY,
    YESTERDAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    THIS_MONTH,
    LAST_MONTH,
    LAST_3_MONTHS,
    LAST_6_MONTHS,
    LAST_10_MONTHS,
    LAST_12_MONTHS,
    FINANCIAL_YEAR,
    CUSTOM
  }

  public static PeriodFilter of(Preset preset, LocalDate from, LocalDate to, LocalDate today) {
    LocalDate month = today.withDayOfMonth(1);
    if (preset == null && from == null && to == null)
      return new PeriodFilter(LocalDate.of(1, 1, 1), today);
    if (preset == null || preset == Preset.CUSTOM) {
      if (from == null || to == null || from.isAfter(to)) throw new Failure(400, "INVALID_RANGE");
      return new PeriodFilter(from, to);
    }
    if (from != null || to != null) throw new Failure(400, "INVALID_RANGE");
    if (preset == Preset.YESTERDAY) return new PeriodFilter(today.minusDays(1), today.minusDays(1));
    if (preset == Preset.LAST_MONTH)
      return new PeriodFilter(month.minusMonths(1), month.minusDays(1));
    return new PeriodFilter(
        switch (preset) {
          case TODAY -> today;
          case LAST_7_DAYS -> today.minusDays(6);
          case LAST_30_DAYS -> today.minusDays(29);
          case THIS_MONTH -> month;
          case LAST_3_MONTHS -> today.minusMonths(3).plusDays(1);
          case LAST_6_MONTHS -> today.minusMonths(6).plusDays(1);
          case LAST_10_MONTHS -> today.minusMonths(10).plusDays(1);
          case LAST_12_MONTHS -> today.minusMonths(12).plusDays(1);
          case FINANCIAL_YEAR ->
              LocalDate.of(today.getYear() - (today.getMonthValue() < 4 ? 1 : 0), 4, 1);
          default -> throw new Failure(400, "INVALID_RANGE");
        },
        today);
  }
}
