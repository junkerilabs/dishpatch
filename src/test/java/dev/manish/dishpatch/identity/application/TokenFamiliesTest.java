package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import dev.manish.dishpatch.identity.domain.RotatingToken;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Rotation over an in-memory store, with a clock the test moves. */
class TokenFamiliesTest {

  private static final Instant START = Instant.parse("2026-12-20T12:00:00Z");
  private static final Duration GRACE = Duration.ofSeconds(10);

  private final MovableClock clock = new MovableClock();
  private final MemoryStore store = new MemoryStore();
  private final List<UUID> reused = new ArrayList<>();
  private final TokenFamilies families =
      new TokenFamilies(
          store, "", Duration.ofHours(8), GRACE, clock, (subject, family) -> reused.add(family));

  @Test
  void rotate_exchangesTheTokenForTheNextInTheSameFamily() {
    UUID subject = UUID.randomUUID();
    RefreshTokens.IssuedRefreshToken first = families.start(subject, Duration.ofDays(30));

    RefreshTokens.Rotation rotation = families.rotate(first.value()).orElseThrow();

    assertThat(rotation.subjectId()).isEqualTo(subject);
    assertThat(rotation.next().value()).isNotEqualTo(first.value());
    assertThat(rotation.next().expiresAt()).isEqualTo(START.plus(Duration.ofHours(8)));
    assertThat(families.rotate(rotation.next().value())).isPresent();
  }

  @Test
  void prefixedToken_keepsItsPrefix_andIsPartOfWhatIsHashed() {
    TokenFamilies apps =
        new TokenFamilies(
            store, "app.", Duration.ofHours(8), GRACE, clock, (subject, family) -> {});
    String first = apps.start(UUID.randomUUID(), Duration.ofDays(30)).value();

    assertThat(first).startsWith("app.");
    // Taking the prefix off, or putting it on, makes no token of the other kind.
    assertThat(families.rotate(first.substring("app.".length()))).isEmpty();
    String browsers = families.start(UUID.randomUUID(), Duration.ofDays(30)).value();
    assertThat(apps.rotate("app." + browsers)).isEmpty();

    assertThat(apps.rotate(first).orElseThrow().next().value()).startsWith("app.");
  }

  @Test
  void rotate_sameTokenWithinGrace_isParallelRefresh() {
    RefreshTokens.IssuedRefreshToken first = families.start(UUID.randomUUID(), Duration.ofDays(30));
    families.rotate(first.value());
    clock.move(GRACE);

    assertThat(families.rotate(first.value())).isPresent();
    assertThat(reused).isEmpty();
  }

  @Test
  void rotate_sameTokenAfterGrace_endsTheWholeFamily() {
    RefreshTokens.IssuedRefreshToken first = families.start(UUID.randomUUID(), Duration.ofDays(30));
    RefreshTokens.Rotation rotation = families.rotate(first.value()).orElseThrow();
    clock.move(GRACE.plusSeconds(1));

    assertThat(families.rotate(first.value())).isEmpty();
    assertThat(families.rotate(rotation.next().value())).isEmpty();
    assertThat(reused).containsExactly(rotation.familyId());
  }

  @Test
  void rotate_unknownExpiredOrEndedToken_isRefused() {
    RefreshTokens.IssuedRefreshToken ended = families.start(UUID.randomUUID(), Duration.ofDays(30));
    families.end(ended.value());
    final RefreshTokens.IssuedRefreshToken expired =
        families.start(UUID.randomUUID(), Duration.ofDays(30));
    families.end("not a token");
    clock.move(Duration.ofHours(8));

    assertThat(families.rotate("not a token")).isEmpty();
    assertThat(families.rotate(ended.value())).isEmpty();
    assertThat(families.rotate(expired.value())).isEmpty();
  }

  @Test
  void end_byFamily_endsEveryTokenInIt() {
    RefreshTokens.IssuedRefreshToken first = families.start(UUID.randomUUID(), Duration.ofDays(30));
    RefreshTokens.Rotation rotation = families.rotate(first.value()).orElseThrow();

    families.end(rotation.familyId());

    assertThat(families.rotate(rotation.next().value())).isEmpty();
  }

  @Test
  void rotate_activeUseCannotExtendTheFamilyPastItsAbsoluteCap() {
    RefreshTokens.IssuedRefreshToken first =
        families.start(UUID.randomUUID(), Duration.ofHours(10));
    String value = first.value();
    // Refresh every hour: each token slides, but the family still ends at the cap (KAN-250).
    for (int hour = 0; hour < 9; hour++) {
      clock.move(Duration.ofHours(1));
      RefreshTokens.Rotation rotation = families.rotate(value).orElseThrow();
      value = rotation.next().value();
      assertThat(rotation.next().expiresAt()).isBeforeOrEqualTo(START.plus(Duration.ofHours(10)));
    }
    clock.move(Duration.ofHours(1));
    assertThat(families.rotate(value)).isEmpty();
  }

  private final class MemoryStore implements TokenFamilies.Store {

    private final Map<String, OperatorRefreshToken> byHash = new HashMap<>();

    @Override
    public Optional<? extends RotatingToken> findLocked(String tokenHash) {
      return Optional.ofNullable(byHash.get(tokenHash));
    }

    @Override
    public void save(
        UUID subjectId,
        UUID familyId,
        String tokenHash,
        Instant expiresAt,
        Instant familyExpiresAt) {
      byHash.put(
          tokenHash,
          new OperatorRefreshToken(
              subjectId, familyId, tokenHash, expiresAt, familyExpiresAt, true, expiresAt));
    }

    @Override
    public void revokeFamily(UUID familyId, Instant now) {
      byHash.values().stream()
          .filter(token -> token.getFamilyId().equals(familyId))
          .forEach(token -> token.revoke(now));
    }
  }

  private static final class MovableClock extends Clock {

    private Instant now = START;

    void move(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
