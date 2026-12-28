package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.OperatorAccessSessions;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * Operators open, suspend, reactivate and archive tenants (KAN-156). Tenant resolution reads the
 * status from the database on every request, so a suspension or archive takes effect at once on
 * every instance. Each change goes to the platform audit log.
 */
public class TenantLifecycle {

  private static final String SLUG_CONSTRAINT = "uq_tenants_slug";

  private final TenantRepository tenants;
  private final OperatorAccessSessions operatorAccess;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param tenants the tenant table
   * @param operatorAccess ends operators' sessions inside a tenant that stops being served
   * @param events where audit events are published
   */
  public TenantLifecycle(
      TenantRepository tenants,
      OperatorAccessSessions operatorAccess,
      ApplicationEventPublisher events) {
    this.tenants = tenants;
    this.operatorAccess = operatorAccess;
    this.events = events;
  }

  /**
   * Opens a tenant.
   *
   * @param slug the tenant's fixed short name, used in the {@code X-Tenant} header
   * @param name the name people read
   * @return the new tenant
   * @throws DomainException with {@code TENANT_SLUG_TAKEN} when another tenant has the slug
   */
  @Transactional
  public Tenant create(String slug, String name) {
    Tenant saved =
        UniqueConstraints.save(
            () -> tenants.saveAndFlush(new Tenant(slug, name.strip())),
            SLUG_CONSTRAINT,
            () ->
                new DomainException(
                    TenantErrorCode.TENANT_SLUG_TAKEN, "Slug %s is already used".formatted(slug)));
    audit("TENANT_CREATED", saved, "Name: %s; Slug: %s".formatted(saved.getName(), slug));
    return saved;
  }

  /**
   * Stops serving a tenant's requests.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @param reason why, kept with the audit entry; empty when none was given
   * @return the tenant after the change
   */
  @Transactional
  public Tenant suspend(UUID id, IfMatch precondition, Optional<String> reason) {
    Tenant suspended = change(id, precondition, Tenant::suspend, "TENANT_SUSPENDED", reason);
    operatorAccess.endAllIn(id);
    return suspended;
  }

  /**
   * Serves a suspended or archived tenant's requests again.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @return the tenant after the change
   */
  @Transactional
  public Tenant reactivate(UUID id, IfMatch precondition) {
    return change(id, precondition, Tenant::reactivate, "TENANT_REACTIVATED", Optional.empty());
  }

  /**
   * Closes a tenant for good, keeping its records.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @param reason why, kept with the audit entry; empty when none was given
   * @return the tenant after the change
   */
  @Transactional
  public Tenant archive(UUID id, IfMatch precondition, Optional<String> reason) {
    Tenant archived = change(id, precondition, Tenant::archive, "TENANT_ARCHIVED", reason);
    operatorAccess.endAllIn(id);
    return archived;
  }

  /**
   * Refuses a change to a tenant that is archived. An unknown tenant passes, so the change itself
   * answers for it.
   *
   * @param id the tenant
   * @throws DomainException with {@code TENANT_ARCHIVED} when it is archived
   */
  @Transactional(readOnly = true)
  public void requireNotArchived(UUID id) {
    if (tenants.findById(id).filter(t -> t.getStatus() == TenantStatus.ARCHIVED).isPresent()) {
      throw new DomainException(
          TenancyErrorCode.TENANT_ARCHIVED, "Reactivate this restaurant before changing it");
    }
  }

  /**
   * Loads a tenant for an operator.
   *
   * @param id the tenant
   * @return the tenant
   * @throws DomainException with {@code NOT_FOUND} when there is none
   */
  Tenant load(UUID id) {
    return tenants
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No tenant %s".formatted(id)));
  }

  private Tenant change(
      UUID id,
      IfMatch precondition,
      Consumer<Tenant> change,
      String action,
      Optional<String> reason) {
    Tenant tenant = load(id);
    precondition.check(tenant.getVersion());
    change.accept(tenant);
    Tenant saved = tenants.saveAndFlush(tenant);
    audit(action, saved, reason.map("Reason: %s"::formatted).orElse(null));
    return saved;
  }

  private void audit(String action, Tenant tenant, String detail) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            null,
            "tenant",
            tenant.getId().toString(),
            tenant.getId(),
            detail));
  }
}
