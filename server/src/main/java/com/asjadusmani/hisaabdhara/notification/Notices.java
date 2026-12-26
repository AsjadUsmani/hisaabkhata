package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.ledger.Journal.ZONE;

import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;

final class Notices {
  enum Channel {
    EMAIL,
    SMS,
    WHATSAPP
  }

  enum Mode {
    OFF,
    SANDBOX,
    RESEND
  }

  enum Trigger {
    BEFORE,
    DUE,
    LATE_3,
    LATE_7,
    LATE_15,
    WEEKLY,
    MONTHLY
  }

  enum Kind {
    PAYMENT,
    PAYMENT_FAILED,
    DUE,
    OVERDUE,
    LIMIT,
    DISPUTE,
    MESSAGE_FAILED,
    SUMMARY
  }

  record Page<T>(List<T> items, UUID nextCursor) {}

  record Ack(String state) {}

  record Decision(
      @NotNull Channel channel,
      boolean granted,
      @NotBlank @Size(max = 240) String evidence,
      @NotNull @Pattern(regexp = "en|hi|mr") String language) {}

  record Consent(
      UUID id,
      Channel channel,
      boolean granted,
      boolean current,
      String language,
      String evidence,
      Instant createdAt) {}

  record Policy(boolean paused, @Min(1) @Max(3) int daily) {}

  record Settings(boolean paused, int daily, long version, Instant nextWindow, boolean inWindow) {}

  record ChannelSetting(
      Channel channel,
      Mode mode,
      long version,
      boolean liveAvailable,
      boolean sandboxAvailable,
      String ratePaise) {}

  record Change(@NotNull Mode mode) {}

  record Rate(@NotNull Channel channel, @NotBlank String ratePaise) {}

  record Usage(
      Channel channel, long simulated, long processed, String estimatedPaise, String spentPaise) {}

  record Spend(List<Usage> items) {}

  record Plan(
      UUID accountId,
      @Size(max = 40) String tag,
      @NotBlank String minimumPaise,
      @NotEmpty @Size(max = 3) List<@NotNull Channel> channels,
      boolean attachPdf) {
    void check() {
      Paise.of(minimumPaise, false);
      if (new HashSet<>(channels).size() != channels.size()) throw invalid();
    }
  }

  record RuleInput(
      @NotBlank @Size(max = 60) String name,
      @NotNull Trigger trigger,
      @Min(1) @Max(30) int beforeDays,
      boolean enabled,
      @Valid @NotNull Plan plan) {}

  record Rule(UUID id, RuleInput config, long version) {}

  record Draft(
      @NotNull Channel channel,
      @NotNull @Pattern(regexp = "en|hi|mr") String language,
      @NotBlank @Size(max = 480) String body) {}

  record Template(
      UUID id, Channel channel, String language, String body, String status, long revision) {}

  record Sample(@NotNull UUID accountId) {}

  record Rendered(String text) {}

  record Candidate(
      UUID accountId,
      Channel channel,
      String language,
      String hash,
      long amount,
      long rate,
      Mode mode,
      String fingerprint) {}

  record Audience(Plan plan, List<Candidate> selected) {}

  record Group(Channel channel, Mode mode, int count, String estimatedPaise) {}

  record Preview(
      UUID id,
      Instant expiresAt,
      int eligible,
      int excluded,
      List<Group> groups,
      String estimatedPaise,
      String sample,
      Instant scheduledAt) {}

  record Run(@NotNull UUID previewId) {}

  record Batch(int queued, int skipped) {}

  record Work(Plan plan, Candidate candidate, UUID rule, long revision, LocalDate day) {}

  record Message(
      UUID id,
      UUID accountId,
      String name,
      Channel channel,
      String state,
      String reason,
      String estimatedPaise,
      Instant createdAt,
      int attempts,
      boolean hasContent) {}

  record History(UUID id, String state, String reason, Instant createdAt) {}

  record Chat(UUID id, String url) {}

  record Content(
      String subject, String text, String html, String statementUrl, String pdf, String qr) {}

  record Preferences(
      @NotNull Set<@NotNull Kind> muted,
      @NotNull Set<@NotNull Kind> push,
      @NotNull Set<@NotNull Kind> email,
      @NotNull Set<@NotNull Kind> whatsapp) {}

  record PrefView(
      Preferences settings,
      long version,
      String pushKey,
      boolean emailAvailable,
      boolean whatsappAvailable) {}

  record Subscription(@NotBlank @Size(max = 2048) String endpoint, boolean enabled) {}

  record Notice(
      UUID id, Kind kind, String detail, boolean seen, Instant createdAt, String external) {}

  static Failure invalid() {
    return new Failure(400, "INVALID_INPUT");
  }

  static Failure conflict(String code) {
    return new Failure(409, code);
  }

  static void version(String tag, long actual) {
    if (!("\"" + actual + "\"").equals(tag)) throw conflict("STALE_VERSION");
  }

  static int limit(int value) {
    if (value < 1 || value > 100) throw invalid();
    return value;
  }

  static <T> Page<T> page(List<T> rows, int limit, java.util.function.Function<T, UUID> key) {
    return new Page<>(
        rows.stream().limit(limit).toList(),
        rows.size() > limit ? key.apply(rows.get(limit - 1)) : null);
  }

  static boolean inWindow(Instant instant) {
    int hour = instant.atZone(ZONE).getHour();
    return hour >= 9 && hour < 20;
  }

  static Instant window(Instant now) {
    if (inWindow(now)) return now;
    var time = now.atZone(ZONE);
    return time.toLocalDate()
        .plusDays(time.getHour() >= 20 ? 1 : 0)
        .atTime(9, 0)
        .atZone(ZONE)
        .toInstant();
  }

  static boolean due(RuleInput r, LocalDate today, LocalDate oldest) {
    return switch (r.trigger()) {
      case WEEKLY -> today.getDayOfWeek() == DayOfWeek.MONDAY;
      case MONTHLY -> today.getDayOfMonth() == 1;
      default ->
          oldest != null
              && oldest
                  .plusDays(
                      switch (r.trigger()) {
                        case BEFORE -> -r.beforeDays();
                        case LATE_3 -> 3;
                        case LATE_7 -> 7;
                        case LATE_15 -> 15;
                        default -> 0;
                      })
                  .equals(today);
    };
  }
}
