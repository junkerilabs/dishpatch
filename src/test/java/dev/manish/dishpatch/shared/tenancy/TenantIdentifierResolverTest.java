package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.cfg.MultiTenancySettings;
import org.junit.jupiter.api.Test;

class TenantIdentifierResolverTest {

  private final TenantIdentifierResolver resolver = new TenantIdentifierResolver();

  @Test
  void resolveCurrentTenantIdentifier_noBoundTenant_isTheNoTenantId() {
    assertThat(resolver.resolveCurrentTenantIdentifier())
        .isEqualTo(TenantIdentifierResolver.NO_TENANT);
  }

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Test
  void resolveCurrentTenantIdentifier_boundTenant_isThatTenant() {
    UUID tenant = UUID.randomUUID();

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(resolver.resolveCurrentTenantIdentifier()).isEqualTo(tenant);
    }
  }

  @Test
  void validateExistingCurrentSessions_isOn() {
    assertThat(resolver.validateExistingCurrentSessions()).isTrue();
  }

  @Test
  void customize_registersItselfWithHibernate() {
    Map<String, Object> properties = new HashMap<>();

    resolver.customize(properties);

    assertThat(properties)
        .containsEntry(MultiTenancySettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver);
  }
}
