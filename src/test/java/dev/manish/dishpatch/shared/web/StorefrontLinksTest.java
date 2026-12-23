package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StorefrontLinksTest {

  private static final URI CONFIGURED = URI.create("http://localhost:5173/verify-email");

  private final StorefrontHosts storefronts = mock(StorefrontHosts.class);
  private final StorefrontLinks links = new StorefrontLinks(storefronts);
  private final UUID tenantId = UUID.randomUUID();

  @Test
  @SuppressWarnings("try")
  void page_verifiedRestaurantDomain_opensThePathOnItOverHttps() {
    String domain = TestData.domain();
    given(storefronts.primaryHost(tenantId)).willReturn(Optional.of(domain));

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      assertThat(links.page(CONFIGURED))
          .isEqualTo(URI.create("https://%s/verify-email".formatted(domain)));
    }
  }

  @Test
  @SuppressWarnings("try")
  void page_keepsTheConfiguredQuery() {
    String domain = TestData.domain();
    given(storefronts.primaryHost(tenantId)).willReturn(Optional.of(domain));

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      assertThat(links.page(URI.create("https://app.example.com:8443/account/reset?from=email")))
          .isEqualTo(URI.create("https://%s/account/reset?from=email".formatted(domain)));
    }
  }

  @Test
  @SuppressWarnings("try")
  void page_restaurantWithNoVerifiedDomain_keepsTheConfiguredPage() {
    given(storefronts.primaryHost(tenantId)).willReturn(Optional.empty());

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      assertThat(links.page(CONFIGURED)).isEqualTo(CONFIGURED);
    }
  }

  @Test
  void page_outsideAnyTenant_keepsTheConfiguredPage() {
    assertThat(links.page(CONFIGURED)).isEqualTo(CONFIGURED);
    verifyNoInteractions(storefronts);
  }
}
