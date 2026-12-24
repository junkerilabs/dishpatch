package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DesignRequestTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

  private final Tenant tenant = new Tenant("pasta-palace", "Pasta Palace");

  @Test
  void aNewRequest_isOpen_withItsNoteTrimmed() {
    DesignRequest request = new DesignRequest(tenant, " New colors \n", "Ana");

    assertThat(request.getNote()).isEqualTo("New colors");
    assertThat(request.getSentBy()).isEqualTo("Ana");
    assertThat(request.getStatus()).isEqualTo(DesignRequestStatus.OPEN);
    assertThat(request.getDoneAt()).isEmpty();
  }

  @Test
  void markingItDoneTwice_keepsTheFirstTime() {
    DesignRequest request = new DesignRequest(tenant, "New colors", "Ana");

    assertThat(request.markDone(NOW)).isTrue();
    assertThat(request.markDone(NOW.plusSeconds(60))).isFalse();

    assertThat(request.getStatus()).isEqualTo(DesignRequestStatus.DONE);
    assertThat(request.getDoneAt()).contains(NOW);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, DesignRequest.MAX_NOTE_LENGTH + 1})
  void aNoteOfTheWrongLength_isRefused(int length) {
    String note = "x".repeat(length);

    assertThatIllegalArgumentException().isThrownBy(() -> new DesignRequest(tenant, note, "Ana"));
  }
}
