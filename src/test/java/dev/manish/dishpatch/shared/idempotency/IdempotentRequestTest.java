package dev.manish.dishpatch.shared.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdempotentRequestTest {

  private static final Map<String, String> BODY = Map.of("item", "momo");

  @Test
  void validKey_isKept() {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_ORDER,
            "user-1",
            "2f1c3b9e-8d7a-4c1e-9f00-1a2b3c4d5e6f",
            BODY);

    assertThat(request.key()).isEqualTo("2f1c3b9e-8d7a-4c1e-9f00-1a2b3c4d5e6f");
    assertThat(request.body()).isEqualTo(BODY);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "has space", "tab\tkey", "naïve"})
  void badKey_isRefusedAsInvalid(String key) {
    assertInvalid(
        () -> IdempotentRequest.of(IdempotentOperation.CREATE_ORDER, "user-1", key, BODY));
  }

  @Test
  void keyLength_isLimitedTo255() {
    assertThat(
            new IdempotentRequest(
                    IdempotentOperation.CREATE_PAYMENT, "user-1", "k".repeat(255), BODY)
                .key())
        .hasSize(255);
    assertInvalid(() ->
        new IdempotentRequest(IdempotentOperation.CREATE_PAYMENT, "user-1", "k".repeat(256), BODY));
  }

  @Test
  void missingKey_isRefusedAsInvalid() {
    assertInvalid(
        () -> IdempotentRequest.of(IdempotentOperation.CREATE_ORDER, "user-1", null, BODY));
  }

  @Test
  void caller_mustBeOneTo200Characters() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new IdempotentRequest(IdempotentOperation.CREATE_ORDER, " ", "key", BODY));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "c".repeat(201), "key", BODY));
  }

  @Test
  void missingParts_areRefused() {
    assertThatNullPointerException()
        .isThrownBy(() -> new IdempotentRequest(null, "user-1", "key", BODY));
    assertThatNullPointerException()
        .isThrownBy(
            () -> new IdempotentRequest(IdempotentOperation.CREATE_ORDER, null, "key", BODY));
    assertThatNullPointerException()
        .isThrownBy(
            () -> new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", null, BODY));
    assertThatNullPointerException()
        .isThrownBy(
            () -> new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", "key", null));
  }

  private static void assertInvalid(Runnable attempt) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(IdempotencyErrorCode.IDEMPOTENCY_KEY_INVALID));
  }
}
