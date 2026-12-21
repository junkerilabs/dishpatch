package dev.manish.dishpatch.coupon.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.KeysetScrollPosition;
import org.springframework.data.domain.ScrollPosition;

class UseCursorTest {

  @Test
  void cursor_roundTripsTheLastUsesTimeAndId() {
    Instant at = Instant.parse("2027-03-15T16:00:00.123456Z");
    UUID id = UUID.randomUUID();
    ScrollPosition position = ScrollPosition.forward(Map.of("createdAt", at, "id", id));

    KeysetScrollPosition decoded =
        (KeysetScrollPosition) UseCursor.decode(UseCursor.encode(position));

    assertThat(decoded.getKeys()).containsEntry("createdAt", at).containsEntry("id", id);
  }

  @Test
  void decode_startsAtTheFirstPageWithoutCursor() {
    assertThat(UseCursor.decode(null).isInitial()).isTrue();
    assertThat(UseCursor.decode(" ").isInitial()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"%%%", "one-part", "2027-03-15T16:00:00Z|not-an-id", "yesterday|x|y"})
  void decode_refusesCursorsThisApiDidNotMake(String plain) {
    String cursor =
        plain.equals("%%%")
            ? plain
            : Base64.getUrlEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> UseCursor.decode(cursor))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED));
  }

  @Test
  void decode_refusesTimesThatAreNotTimes() {
    String cursor =
        Base64.getUrlEncoder()
            .encodeToString(
                "yesterday|%s".formatted(UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> UseCursor.decode(cursor)).isInstanceOf(DomainException.class);
  }
}
