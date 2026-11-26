package id.hisrupiahflow.rail;

public final class Money {
  private Money() {}

  public static long whole(Object raw) {
    if (!(raw instanceof String s) || !s.matches("[1-9][0-9]{0,18}"))
      throw new IllegalArgumentException("Enter a positive whole-rupiah amount as digits.");
    try {
      return Long.parseLong(s);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Amount exceeds the supported range.");
    }
  }

  public static long bank(String value, String currency) {
    if (!"IDR".equals(currency) || value == null || !value.endsWith(".00"))
      throw new IllegalArgumentException("Expected an exact IDR amount ending in .00.");
    return whole(value.substring(0, value.length() - 3));
  }

  public static String bankValue(long amount) {
    if (amount < 1) throw new IllegalArgumentException("Amount must be positive.");
    return Long.toString(amount) + ".00";
  }
}
