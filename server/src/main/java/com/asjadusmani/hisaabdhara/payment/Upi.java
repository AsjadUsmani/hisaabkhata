package com.asjadusmani.hisaabdhara.payment;

import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.*;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.imageio.ImageIO;

public final class Upi {
  public record Payee(String name, String upiId) {}

  public record Code(String uri, String image) {}

  static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  public static Code create(Payee payee, UUID id, Long amount) {
    String uri =
        "upi://pay?pa="
            + encode(payee.upiId())
            + "&pn="
            + encode(payee.name())
            + (id == null
                ? ""
                : "&tr="
                    + id.toString().replace("-", "")
                    + "&am="
                    + BigDecimal.valueOf(amount, 2).toPlainString())
            + "&cu=INR";
    try (var out = new ByteArrayOutputStream()) {
      var matrix = new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 512, 512);
      var image = new BufferedImage(512, 512, BufferedImage.TYPE_BYTE_BINARY);
      for (int y = 0; y < 512; y++)
        for (int x = 0; x < 512; x++) image.setRGB(x, y, matrix.get(x, y) ? 0 : 0xffffff);
      ImageIO.write(image, "png", out);
      return new Code(
          uri, "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray()));
    } catch (IOException | WriterException e) {
      throw new IllegalStateException("QR encoding failed", e);
    }
  }
}
