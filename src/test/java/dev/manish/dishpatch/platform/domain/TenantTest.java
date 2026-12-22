package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class TenantTest {

  @Test
  void lifecycle_movesBetweenActiveSuspendedAndArchived() {
    Tenant tenant = new Tenant("pasta", "Pasta");

    tenant.suspend();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
    tenant.reactivate();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
    tenant.archive();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ARCHIVED);
    tenant.reactivate();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
    tenant.suspend();
    tenant.archive();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ARCHIVED);
  }

  @Test
  void lifecycle_changeTheStatusDoesNotAllow_isRefused() {
    Tenant tenant = new Tenant("pasta", "Pasta");

    assertConflict(tenant::reactivate);
    tenant.archive();
    assertConflict(tenant::suspend);
    assertConflict(tenant::archive);
  }

  @Test
  void rename_trimsTheName() {
    Tenant tenant = new Tenant("pasta", "Pasta");

    tenant.rename("  Pasta Palace ");

    assertThat(tenant.getName()).isEqualTo("Pasta Palace");
  }

  private static void assertConflict(Runnable change) {
    assertThatThrownBy(change::run)
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(TenantErrorCode.TENANT_STATUS_CONFLICT);
  }
}
