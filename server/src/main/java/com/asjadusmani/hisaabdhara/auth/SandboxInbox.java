package com.asjadusmani.hisaabdhara.auth;

import com.asjadusmani.hisaabdhara.shared.Failure;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

interface ChallengeDelivery {
  void deliver(UUID challenge, String destination, String secret);
}

@Component
class SandboxInbox implements ChallengeDelivery {
  private final boolean enabled;
  private final Path directory;

  SandboxInbox(@Value("${hd.sandbox}") boolean enabled, @Value("${hd.inbox}") String inbox) {
    this.enabled = enabled;
    this.directory = Path.of(inbox);
  }

  @Override
  public void deliver(UUID challenge, String destination, String secret) {
    if (!enabled) throw new Failure(503, "DELIVERY_NOT_CONFIGURED");
    try {
      Files.createDirectories(directory);
      Files.writeString(
          directory.resolve(challenge + ".txt"), secret, StandardOpenOption.CREATE_NEW);
    } catch (IOException e) {
      throw new Failure(503, "INBOX_UNAVAILABLE");
    }
  }
}
