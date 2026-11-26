package id.hisrupiahflow.wallet;

import com.google.zxing.*;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.ByteArrayOutputStream;
import java.util.Map;

public final class Qr {
  private Qr() {}

  public static byte[] png(String value) {
    try (var out = new ByteArrayOutputStream()) {
      var bits =
          new QRCodeWriter()
              .encode(value, BarcodeFormat.QR_CODE, 320, 320, Map.of(EncodeHintType.MARGIN, 4));
      MatrixToImageWriter.writeToStream(bits, "PNG", out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException("QR encoding failed", e);
    }
  }
}
