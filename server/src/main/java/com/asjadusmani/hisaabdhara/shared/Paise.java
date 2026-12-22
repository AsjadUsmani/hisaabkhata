package com.asjadusmani.hisaabdhara.shared;

public final class Paise {
  private Paise() {}

  public static long of(String amount, boolean positive) {
    if (amount == null || !amount.matches("0|[1-9][0-9]{0,18}") || positive && amount.equals("0"))
      throw new Failure(400, "INVALID_AMOUNT");
    try {
      return Long.parseLong(amount);
    } catch (NumberFormatException e) {
      throw new Failure(400, "INVALID_AMOUNT");
    }
  }

  public static long add(long a, long b) {
    try {
      return Math.addExact(a, b);
    } catch (ArithmeticException ex) {
      throw new Failure(422, "BALANCE_OVERFLOW");
    }
  }
}
