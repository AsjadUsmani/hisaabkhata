import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;

/** Run from the repository root. No private key is printed or committed. */
public final class PushKeys {
  public static void main(String[] args) throws Exception {
    Path file = Path.of(".env.push");
    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    var pair = generator.generateKeyPair();
    var point = ((ECPublicKey) pair.getPublic()).getW();
    var bytes = new byte[65];
    bytes[0] = 4;
    int end = 33;
    for (var coordinate : List.of(point.getAffineX(), point.getAffineY())) {
      var value = coordinate.toByteArray();
      int count = Math.min(value.length, 32);
      System.arraycopy(value, value.length - count, bytes, end - count, count);
      end += 32;
    }
    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } else {
      Files.createFile(file);
    }
    Files.writeString(
        file,
        "HD_PUSH_PUBLIC="
            + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            + "\nHD_PUSH_PRIVATE="
            + Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())
            + "\n");
  }
}
