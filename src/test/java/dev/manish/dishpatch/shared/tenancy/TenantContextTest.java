package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.logging.LogFields;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

// Scopes here are opened only to be closed, which javac's "try" lint reports.
@SuppressWarnings("try")
class TenantContextTest {

  private static final UUID OUTER = UUID.fromString("0193c7a0-0000-7000-8000-000000000001");
  private static final UUID INNER = UUID.fromString("0193c7a0-0000-7000-8000-000000000002");

  @Test
  void current_outsideAnyScope_isEmpty() {
    assertThat(TenantContext.current()).isEmpty();
    assertThatThrownBy(TenantContext::require).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void open_bindsTenantAndLogField_andCloseClearsBoth() {
    try (TenantContext.Scope scope = TenantContext.open(OUTER)) {
      assertThat(TenantContext.require()).isEqualTo(OUTER);
      assertThat(MDC.get(LogFields.TENANT_ID)).isEqualTo(OUTER.toString());
    }
    assertThat(TenantContext.current()).isEmpty();
    assertThat(MDC.get(LogFields.TENANT_ID)).isNull();
  }

  @Test
  void close_ofNestedScope_restoresOuterTenant() {
    try (TenantContext.Scope outer = TenantContext.open(OUTER)) {
      try (TenantContext.Scope inner = TenantContext.open(INNER)) {
        assertThat(TenantContext.require()).isEqualTo(INNER);
      }
      assertThat(TenantContext.require()).isEqualTo(OUTER);
      assertThat(MDC.get(LogFields.TENANT_ID)).isEqualTo(OUTER.toString());
    }
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void close_whenWorkThrows_stillClearsTenant() {
    assertThatThrownBy(
            () -> {
              try (TenantContext.Scope scope = TenantContext.open(OUTER)) {
                throw new IllegalArgumentException("work failed");
              }
            })
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void open_withNullTenant_isRejected() {
    assertThatThrownBy(() -> TenantContext.open(null)).isInstanceOf(IllegalArgumentException.class);
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void scope_isBoundToItsThread() throws InterruptedException {
    UUID[] seenOnOtherThread = new UUID[1];
    try (TenantContext.Scope scope = TenantContext.open(OUTER)) {
      Thread other =
          Thread.ofVirtual()
              .start(() -> seenOnOtherThread[0] = TenantContext.current().orElse(null));
      other.join();
    }
    assertThat(seenOnOtherThread[0]).isNull();
  }
}
