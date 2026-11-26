package id.hisrupiahflow.core;

public class Fault extends RuntimeException {
  public final int status;
  public final String code;

  public Fault(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public static Fault conflict(String code, String message) {
    return new Fault(409, code, message);
  }
}
