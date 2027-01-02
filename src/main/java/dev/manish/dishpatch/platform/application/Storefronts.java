package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.platform.domain.CustomerApp;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.cache.TenantKeyGenerator;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.PublicClientKeys;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * The storefront's client configuration and the tenant branding behind it (KAN-80). The
 * configuration is cached per tenant and dropped whenever the branding changes.
 */
public class Storefronts {

  /** The cache of client configurations, by tenant. */
  public static final String CLIENT_CONFIG = "client-config";

  private static final String APP_ID_CONSTRAINT = "uq_tenants_app_store_id";

  private final TenantRepository tenants;
  private final List<PublicClientKeys> keySources;
  private final ImageUploads uploads;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param tenants the tenant table
   * @param keySources the public keys each module adds
   * @param uploads deletes logos no storefront shows any more
   * @param events publishes audit events
   */
  public Storefronts(
      TenantRepository tenants,
      List<PublicClientKeys> keySources,
      ImageUploads uploads,
      ApplicationEventPublisher events) {
    this.tenants = tenants;
    this.keySources = List.copyOf(keySources);
    this.uploads = uploads;
    this.events = events;
  }

  /**
   * The bound tenant's client configuration.
   *
   * @return the configuration
   */
  @Cacheable(cacheNames = CLIENT_CONFIG, keyGenerator = TenantKeyGenerator.NAME)
  @Transactional(readOnly = true)
  public ClientConfig clientConfig() {
    Tenant tenant = current();
    Map<String, String> keys = new HashMap<>();
    keySources.forEach(source -> keys.putAll(source.publicClientKeys()));
    return new ClientConfig(tenant.getName(), tenant.getBranding(), tenant.getCustomerApp(), keys);
  }

  /**
   * The bound tenant, for staff to read its branding and version.
   *
   * @return the tenant
   */
  @Transactional(readOnly = true)
  public Tenant tenant() {
    return current();
  }

  /**
   * Replaces the bound tenant's branding and legal links.
   *
   * @param precondition the version the caller read
   * @param branding the new branding
   * @return the tenant after the change
   * @throws DomainException with {@code STALE_VERSION} when the tenant changed since it was read
   */
  @Transactional
  @CacheEvict(cacheNames = CLIENT_CONFIG, allEntries = true)
  public Tenant changeBranding(IfMatch precondition, Branding branding) {
    Tenant tenant = current();
    precondition.check(tenant.getVersion());
    Branding before = tenant.getBranding();
    tenant.changeBranding(branding).ifPresent(uploads::scheduleDelete);
    return saveChanged(tenant, "TENANT_BRANDING_CHANGED", before);
  }

  /**
   * Replaces the bound tenant's own app in the stores.
   *
   * @param precondition the version the caller read
   * @param app the new app
   * @return the tenant after the change
   * @throws DomainException with {@code STALE_VERSION} when the tenant changed since it was read,
   *     {@code TENANT_APP_ID_FIXED} when its app has another id already, or {@code
   *     TENANT_APP_ID_TAKEN} when another restaurant's app has the id
   */
  @Transactional
  @CacheEvict(cacheNames = CLIENT_CONFIG, allEntries = true)
  public Tenant changeCustomerApp(IfMatch precondition, CustomerApp app) {
    Tenant tenant = current();
    precondition.check(tenant.getVersion());
    CustomerApp before = tenant.getCustomerApp();
    tenant.changeCustomerApp(app);
    Tenant saved =
        UniqueConstraints.save(
            () -> tenants.saveAndFlush(tenant),
            APP_ID_CONSTRAINT,
            () ->
                new DomainException(
                    TenantErrorCode.TENANT_APP_ID_TAKEN,
                    "App id %s is already used".formatted(app.storeId())));
    events.publishEvent(
        new AuditEvent(
                "TENANT_APP_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "tenant",
                saved.getId().toString())
            .withDetail(
                new ChangeSummary()
                    .add("app id", before.storeId(), app.storeId())
                    .add("Apple team", before.appleTeamId(), app.appleTeamId())
                    .add(
                        "Android keys",
                        String.join(" ", before.androidCertificates()),
                        String.join(" ", app.androidCertificates()))
                    .add("App Store", before.appStoreUrl(), app.appStoreUrl())
                    .add("Google Play", before.playStoreUrl(), app.playStoreUrl())
                    .text()));
    return saved;
  }

  /**
   * Shows a checked upload as the bound tenant's logo.
   *
   * @param precondition the version the caller read
   * @param image the checked upload
   * @return the tenant after the change
   * @throws DomainException with {@code STALE_VERSION} when the tenant changed since it was read
   */
  @Transactional
  @CacheEvict(cacheNames = CLIENT_CONFIG, allEntries = true)
  public Tenant showLogo(IfMatch precondition, StoredImage image) {
    Tenant tenant = current();
    precondition.check(tenant.getVersion());
    Branding before = tenant.getBranding();
    tenant.showLogo(image).ifPresent(uploads::scheduleDelete);
    return saveChanged(tenant, "TENANT_LOGO_CHANGED", before);
  }

  private Tenant saveChanged(Tenant tenant, String action, Branding before) {
    Tenant saved = tenants.saveAndFlush(tenant);
    Branding after = saved.getBranding();
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, "tenant", saved.getId().toString())
            .withDetail(
                new ChangeSummary()
                    .add("Color", before.brandColor(), after.brandColor())
                    .add("Logo", before.logoUrl(), after.logoUrl())
                    .add("Terms", before.termsUrl(), after.termsUrl())
                    .add("Privacy", before.privacyUrl(), after.privacyUrl())
                    .text()));
    return saved;
  }

  private Tenant current() {
    return tenants
        .findById(TenantContext.require())
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No tenant"));
  }
}
