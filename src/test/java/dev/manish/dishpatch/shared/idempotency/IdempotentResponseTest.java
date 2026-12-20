package dev.manish.dishpatch.shared.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class IdempotentResponseTest {

  @Test
  void newResponse_hasNoReplayHeader() {
    ResponseEntity<String> entity =
        new IdempotentResponse<>(HttpStatus.CREATED, "MS-1", false).toResponseEntity();

    assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(entity.getBody()).isEqualTo("MS-1");
    assertThat(entity.getHeaders().containsHeader(IdempotentResponse.REPLAYED_HEADER)).isFalse();
  }

  @Test
  void replayedResponse_saysSo() {
    ResponseEntity<String> entity =
        new IdempotentResponse<>(HttpStatus.CREATED, "MS-1", true).toResponseEntity();

    assertThat(entity.getHeaders().getFirst(IdempotentResponse.REPLAYED_HEADER)).isEqualTo("true");
  }
}
