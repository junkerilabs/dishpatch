package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class IfMatchTest {

  @Test
  void etag_isTheStrongVersion() {
    assertThat(IfMatch.etag(7).formattedTag()).isEqualTo("\"7\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"7\"", "\"3\", \"7\"", "*"})
  void check_acceptsTheCurrentVersionOrAnyTag(String header) {
    assertThatCode(() -> IfMatch.require(header).check(7)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"6\"", "W/\"7\"", "\"7 \""})
  void check_refusesAnotherOrWeakTag(String header) {
    IfMatch precondition = IfMatch.require(header);

    assertThatThrownBy(() -> precondition.check(7))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.PRECONDITION_FAILED));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void require_refusesMissingHeader(String header) {
    assertThatThrownBy(() -> IfMatch.require(header))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.PRECONDITION_REQUIRED));
  }
}
