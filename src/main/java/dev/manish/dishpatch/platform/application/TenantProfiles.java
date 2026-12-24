package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.persistence.LikePatterns;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Operators find tenants and change their name and branding (KAN-156). Branding goes through the
 * same use case the restaurant's owner uses, inside the tenant's context, so the change lands in
 * the tenant's own audit log marked as an operator's.
 */
public class TenantProfiles {

  private final TenantRepository tenants;
  private final TenantLifecycle lifecycle;
  private final Storefronts storefronts;
  private final LogoUploads logos;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param tenants the tenant table
   * @param lifecycle loads tenants for operators
   * @param storefronts the branding use cases
   * @param logos the logo upload use cases
   * @param events where audit events are published
   */
  public TenantProfiles(
      TenantRepository tenants,
      TenantLifecycle lifecycle,
      Storefronts storefronts,
      LogoUploads logos,
      ApplicationEventPublisher events) {
    this.tenants = tenants;
    this.lifecycle = lifecycle;
    this.storefronts = storefronts;
    this.logos = logos;
    this.events = events;
  }

  /**
   * Pages tenants.
   *
   * @param status only this status, or {@code null} for all
   * @param text text in the name or slug, or {@code null}
   * @param pageable the page, with an allowed order
   * @return one page of tenants
   */
  @Transactional(readOnly = true)
  public Page<Tenant> list(TenantStatus status, String text, Pageable pageable) {
    return tenants.search(status, LikePatterns.containing(text), pageable);
  }

  /**
   * Reads one tenant.
   *
   * @param id the tenant
   * @return the tenant
   */
  @Transactional(readOnly = true)
  public Tenant get(UUID id) {
    return lifecycle.load(id);
  }

  /**
   * Renames a tenant.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @param name the new name
   * @return the tenant after the change
   */
  @Transactional
  public Tenant rename(UUID id, IfMatch precondition, String name) {
    Tenant tenant = lifecycle.load(id);
    precondition.check(tenant.getVersion());
    String before = tenant.getName();
    tenant.rename(name);
    Tenant saved = tenants.saveAndFlush(tenant);
    events.publishEvent(
        new AuditEvent(
            "TENANT_RENAMED",
            AuditEvent.Outcome.SUCCESS,
            null,
            "tenant",
            saved.getId().toString(),
            saved.getId(),
            new ChangeSummary().add("Name", before, saved.getName()).text()));
    return saved;
  }

  /**
   * Changes a tenant's branding as its owner would.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @param branding the new branding
   * @return the tenant after the change
   */
  public Tenant changeBranding(UUID id, IfMatch precondition, Branding branding) {
    return inTenant(id, () -> storefronts.changeBranding(precondition, branding));
  }

  /**
   * Signs one logo upload for a tenant, as its owner would.
   *
   * @param id the tenant
   * @param file the file's type and size
   * @return the signed upload
   */
  public UploadTicket logoTicket(UUID id, ImageUploadRequest file) {
    return inTenant(id, () -> logos.ticket(file));
  }

  /**
   * Shows an uploaded logo as its owner would.
   *
   * @param id the tenant
   * @param precondition the version the operator read
   * @param publicId the upload's id
   * @return the tenant after the change
   */
  public Tenant attachLogo(UUID id, IfMatch precondition, String publicId) {
    return inTenant(id, () -> logos.attach(precondition, publicId));
  }

  @SuppressWarnings("try")
  private <T> T inTenant(UUID id, Supplier<T> action) {
    lifecycle.load(id);
    try (TenantContext.Scope scope = TenantContext.open(id)) {
      return action.get();
    }
  }
}
