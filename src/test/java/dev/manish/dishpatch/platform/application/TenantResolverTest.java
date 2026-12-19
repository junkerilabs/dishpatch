package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantResolverTest {

  private final TenantDomainRepository domains = mock();
  private final TenantResolver resolver = new TenantResolver(mock(TenantRepository.class), domains);

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "  ")
  void resolve_noHeaderAndNoHost_requiresTheTenantWithoutLookup(String host) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> resolver.resolve(null, host))
        .satisfies(
            refusal -> assertThat(refusal.code()).isEqualTo(TenancyErrorCode.TENANT_REQUIRED));
    verifyNoInteractions(domains);
  }
}
