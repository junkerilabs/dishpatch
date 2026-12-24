package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Operators attach storefront domains to tenants (KAN-158). A new domain routes nothing until the
 * tenant publishes its verification token in a DNS TXT record and an operator verifies it. Tenant
 * resolution reads domains from the database on every request, so a change takes effect at once on
 * every instance. Each change goes to the platform audit log.
 */
public class TenantDomains {

  private static final String DOMAIN_CONSTRAINT = "uq_tenant_domains_domain";
  private static final String TARGET = "tenant_domain";

  private final TenantLifecycle tenants;
  private final TenantDomainRepository domains;
  private final DnsTxtRecords dns;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param tenants loads the tenant
   * @param domains the domain table
   * @param dns reads TXT records
   * @param events where audit events are published
   * @param transactions runs the reads and the write around the DNS lookup
   * @param clock when a domain was verified
   */
  public TenantDomains(
      TenantLifecycle tenants,
      TenantDomainRepository domains,
      DnsTxtRecords dns,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.tenants = tenants;
    this.domains = domains;
    this.dns = dns;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * A tenant's domains.
   *
   * @param tenantId the tenant
   * @return its domains in alphabetical order
   * @throws DomainException with {@code NOT_FOUND} when there is no such tenant
   */
  @Transactional(readOnly = true)
  public List<TenantDomain> list(UUID tenantId) {
    tenants.load(tenantId);
    return domains.findByTenantIdOrderByDomain(tenantId);
  }

  /**
   * Adds an unverified domain to a tenant.
   *
   * @param tenantId the tenant
   * @param domain the host name as the operator typed it; international names are accepted
   * @return the new domain with the TXT record to publish
   * @throws DomainException with {@code TENANT_DOMAIN_INVALID} for a name that is not a host name,
   *     {@code TENANT_DOMAIN_TAKEN} when any tenant already has it, or {@code
   *     TENANT_DOMAIN_LIMIT_REACHED} when the tenant has the most domains it may
   */
  @Transactional
  public TenantDomain add(UUID tenantId, String domain) {
    Tenant tenant = tenants.load(tenantId);
    String host =
        TenantDomain.canonical(domain)
            .orElseThrow(() ->
                new DomainException(
                    TenantErrorCode.TENANT_DOMAIN_INVALID,
                    "%s is not a host name".formatted(domain)));
    if (domains.countByTenantId(tenantId) >= TenantDomain.MAX_PER_TENANT) {
      throw new DomainException(
          TenantErrorCode.TENANT_DOMAIN_LIMIT_REACHED,
          "A tenant may have %d domains".formatted(TenantDomain.MAX_PER_TENANT));
    }
    TenantDomain saved =
        UniqueConstraints.save(
            () -> domains.saveAndFlush(new TenantDomain(tenant, host)),
            DOMAIN_CONSTRAINT,
            () ->
                new DomainException(
                    TenantErrorCode.TENANT_DOMAIN_TAKEN, "%s is already used".formatted(host)));
    audit("TENANT_DOMAIN_ADDED", tenantId, saved);
    return saved;
  }

  /**
   * Checks the domain's TXT record and, when it holds the token, lets the domain route requests.
   * Verifying a domain that is already verified changes nothing.
   *
   * @param tenantId the tenant
   * @param domainId the domain
   * @return the domain after the check
   * @throws DomainException with {@code TENANT_DOMAIN_NOT_VERIFIED} when no record holds the token,
   *     or {@code SERVICE_UNAVAILABLE} when DNS cannot be asked
   */
  public TenantDomain verify(UUID tenantId, UUID domainId) {
    TenantDomain domain = transactions.execute(status -> load(tenantId, domainId));
    if (domain.getVerifiedAt().isPresent()) {
      return domain;
    }
    // The DNS round trip runs outside any transaction, so a slow resolver holds no connection.
    List<String> records = dns.lookUp(domain.getRecordName());
    return transactions.execute(status -> {
      TenantDomain current = load(tenantId, domainId);
      if (current.getVerifiedAt().isPresent()) {
        return current;
      }
      if (records.stream().noneMatch(current::isProvedBy)) {
        throw new DomainException(
            TenantErrorCode.TENANT_DOMAIN_NOT_VERIFIED,
            "No TXT record at %s holds the verification token".formatted(current.getRecordName()));
      }
      current.markVerified(clock.instant());
      TenantDomain saved = domains.saveAndFlush(current);
      audit("TENANT_DOMAIN_VERIFIED", tenantId, saved);
      return saved;
    });
  }

  /**
   * Removes a domain, so it stops routing requests at once.
   *
   * @param tenantId the tenant
   * @param domainId the domain
   */
  @Transactional
  public void remove(UUID tenantId, UUID domainId) {
    TenantDomain domain = load(tenantId, domainId);
    domains.delete(domain);
    audit("TENANT_DOMAIN_REMOVED", tenantId, domain);
  }

  private TenantDomain load(UUID tenantId, UUID domainId) {
    return domains
        .findByIdAndTenantId(domainId, tenantId)
        .orElseThrow(() ->
            new DomainException(PlatformErrorCode.NOT_FOUND, "No domain %s".formatted(domainId)));
  }

  private void audit(String action, UUID tenantId, TenantDomain domain) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            null,
            TARGET,
            domain.getId().toString(),
            tenantId,
            domain.getDomain()));
  }
}
