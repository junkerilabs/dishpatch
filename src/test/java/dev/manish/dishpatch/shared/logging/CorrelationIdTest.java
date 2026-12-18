package dev.manish.dishpatch.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

class CorrelationIdTest {

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "0193b7a2-1c4e-7b1a-9f00-000000000001", "trace.id_01"})
  void isValid_allowedForm_isTrue(String id) {
    assertThat(CorrelationId.isValid(id)).isTrue();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"has space", "line\nbreak", "quote\"", "café"})
  void isValid_otherForms_isFalse(String id) {
    assertThat(CorrelationId.isValid(id)).isFalse();
  }

  @Test
  void isValid_longerThan64_isFalse() {
    assertThat(CorrelationId.isValid("a".repeat(64))).isTrue();
    assertThat(CorrelationId.isValid("a".repeat(65))).isFalse();
  }

  @Test
  void generate_returnsUuid() {
    assertThat(UUID.fromString(CorrelationId.generate())).isNotNull();
  }

  @Test
  void current_outsideRequest_isEmpty() {
    assertThat(CorrelationId.current()).isEmpty();
  }

  @Test
  void supplyWith_storedId_isCurrentDuringWorkAndRemovedAfter() {
    String seen = CorrelationId.supplyWith("job-42", () -> CorrelationId.current().orElseThrow());

    assertThat(seen).isEqualTo("job-42");
    assertThat(CorrelationId.current()).isEmpty();
  }

  @Test
  void supplyWith_invalidOrMissingId_generatesOne() {
    String fromNull = CorrelationId.supplyWith(null, () -> CorrelationId.current().orElseThrow());
    String fromBad =
        CorrelationId.supplyWith("bad id", () -> CorrelationId.current().orElseThrow());

    assertThat(CorrelationId.isValid(fromNull)).isTrue();
    assertThat(fromBad).isNotEqualTo("bad id");
  }

  @Test
  void callWith_nested_restoresOuterIdEvenWhenWorkFails() {
    MDC.put(LogFields.REQUEST_ID, "outer");
    AtomicReference<String> inner = new AtomicReference<>();

    assertThatThrownBy(() ->
            CorrelationId.callWith(
                "inner",
                () -> {
                  inner.set(CorrelationId.current().orElseThrow());
                  throw new IllegalStateException("job failed");
                }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(inner.get()).isEqualTo("inner");
    assertThat(CorrelationId.current()).contains("outer");
  }

  @Test
  void callWith_returnsWorkResultAndRemovesIdAfter() throws Exception {
    String seen = CorrelationId.callWith("job-7", () -> CorrelationId.current().orElseThrow());

    assertThat(seen).isEqualTo("job-7");
    assertThat(CorrelationId.current()).isEmpty();
  }
}
