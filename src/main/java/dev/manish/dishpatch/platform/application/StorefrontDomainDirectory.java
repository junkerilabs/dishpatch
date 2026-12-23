package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a restaurant's storefront host names for other modules (KAN-232). */
@Service
public class StorefrontDomainDirectory implements StorefrontHosts {

  private final TenantDomainRepository domains;

  /**
   * Creates the directory.
   *
   * @param domains the host names of every tenant
   */
  public StorefrontDomainDirectory(TenantDomainRepository domains) {
    this.domains = domains;
  }

  @Override
  @Transactional(readOnly = true)
  public List<String> hosts(UUID tenantId) {
    return domains.findByTenantIdOrderByDomain(tenantId).stream()
        .map(TenantDomain::getDomain)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<String> primaryHost(UUID tenantId) {
    return domains
        .findFirstByTenantIdAndVerifiedAtIsNotNullOrderByVerifiedAtAscDomainAsc(tenantId)
        .map(TenantDomain::getDomain);
  }
}
