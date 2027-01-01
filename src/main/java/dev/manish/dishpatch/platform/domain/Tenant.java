package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.media.ShownImage;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One restaurant business. Every tenant-owned row points at a tenant, and every request outside the
 * platform API names one (ADR 0012).
 *
 * <p>Not final: Hibernate subclasses it for lazy references, such as {@link
 * TenantDomain#getTenant}.
 */
@Entity
@GlobalEntity("the tenants themselves; read to resolve a request before any tenant is bound")
@Table(name = "tenants")
public class Tenant extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private String slug;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private TenantStatus status;

  @Embedded
  @AttributeOverride(name = "url", column = @Column(name = "logo_url"))
  @AttributeOverride(name = "publicId", column = @Column(name = "logo_public_id"))
  private ShownImage logo = ShownImage.none();

  private String brandColor;

  private String termsUrl;

  private String privacyUrl;

  private String appStoreId;

  private String appAppleTeamId;

  @Column(nullable = false)
  private List<String> appAndroidCertificates = new ArrayList<>();

  private String appStoreUrl;

  private String playStoreUrl;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Tenant() {}

  /**
   * A new, active tenant.
   *
   * @param slug the tenant's name in the {@code X-Tenant} header: lower-case letters, digits and
   *     hyphens, checked by the database
   * @param name the business name people read
   */
  public Tenant(String slug, String name) {
    this.slug = Objects.requireNonNull(slug, "slug");
    this.name = Objects.requireNonNull(name, "name");
    this.status = TenantStatus.ACTIVE;
  }

  /**
   * The tenant's name in the {@code X-Tenant} header. It never changes, because clients store it.
   *
   * @return the slug
   */
  public String getSlug() {
    return slug;
  }

  /**
   * The business name.
   *
   * @return the name people read
   */
  public String getName() {
    return name;
  }

  /**
   * Whether the tenant's requests are served.
   *
   * @return the current status
   */
  public TenantStatus getStatus() {
    return status;
  }

  /**
   * The optimistic lock version, raised by every update.
   *
   * @return the version the row had when it was loaded or last saved
   */
  public long getVersion() {
    return version;
  }

  /**
   * Changes the name people read.
   *
   * @param newName the new name
   */
  public void rename(String newName) {
    name = Objects.requireNonNull(newName, "newName").strip();
  }

  /**
   * Stops serving the tenant's requests while keeping its data.
   *
   * @throws DomainException with {@code TENANT_STATUS_CONFLICT} unless the tenant is active
   */
  public void suspend() {
    move(TenantStatus.SUSPENDED, TenantStatus.ACTIVE);
  }

  /**
   * Serves a suspended or archived tenant's requests again.
   *
   * @throws DomainException with {@code TENANT_STATUS_CONFLICT} when the tenant is already active
   */
  public void reactivate() {
    move(TenantStatus.ACTIVE, TenantStatus.SUSPENDED, TenantStatus.ARCHIVED);
  }

  /**
   * Closes the tenant for good while keeping its records.
   *
   * @throws DomainException with {@code TENANT_STATUS_CONFLICT} when it is already archived
   */
  public void archive() {
    move(TenantStatus.ARCHIVED, TenantStatus.ACTIVE, TenantStatus.SUSPENDED);
  }

  private void move(TenantStatus to, TenantStatus... from) {
    if (!List.of(from).contains(status)) {
      throw new DomainException(
          TenantErrorCode.TENANT_STATUS_CONFLICT,
          "A tenant that is %s cannot become %s".formatted(status, to));
    }
    status = to;
  }

  /**
   * The storefront's branding and legal links.
   *
   * @return the branding, with empty parts as {@code null}
   */
  public Branding getBranding() {
    return new Branding(logo().url(), brandColor, termsUrl, privacyUrl);
  }

  /**
   * Replaces the storefront's branding and legal links.
   *
   * @param branding the new branding; {@link Branding#NONE} clears it, and the address of the
   *     uploaded logo keeps that logo
   * @return the uploaded logo it no longer shows, to delete
   */
  public Optional<String> changeBranding(Branding branding) {
    Objects.requireNonNull(branding, "branding");
    this.brandColor = branding.brandColor();
    this.termsUrl = branding.termsUrl();
    this.privacyUrl = branding.privacyUrl();
    return show(logo().at(branding.logoUrl()));
  }

  /**
   * The restaurant's own app in the stores.
   *
   * @return the app, with empty parts as {@code null}
   */
  public CustomerApp getCustomerApp() {
    return new CustomerApp(
        appStoreId, appAppleTeamId, appAndroidCertificates, appStoreUrl, playStoreUrl);
  }

  /**
   * Replaces the restaurant's own app in the stores. Its id is chosen once: the stores never let it
   * change, also when the restaurant gets another web address.
   *
   * @param app the app
   * @throws DomainException with {@code TENANT_APP_ID_FIXED} when it has another id already
   */
  public void changeCustomerApp(CustomerApp app) {
    if (appStoreId != null && !appStoreId.equals(app.storeId())) {
      throw new DomainException(
          TenantErrorCode.TENANT_APP_ID_FIXED,
          "The app's id is %s and can't change".formatted(appStoreId));
    }
    this.appStoreId = app.storeId();
    this.appAppleTeamId = app.appleTeamId();
    this.appAndroidCertificates = new ArrayList<>(app.androidCertificates());
    this.appStoreUrl = app.appStoreUrl();
    this.playStoreUrl = app.playStoreUrl();
  }

  /**
   * Shows an uploaded logo.
   *
   * @param uploaded the checked upload
   * @return the uploaded logo it replaces, to delete
   */
  public Optional<String> showLogo(StoredImage uploaded) {
    return show(ShownImage.of(uploaded));
  }

  private Optional<String> show(ShownImage next) {
    Optional<String> replaced = logo().uploadReplacedBy(next);
    this.logo = next;
    return replaced;
  }

  /** The logo; Hibernate loads one with no column set as {@code null}. */
  private ShownImage logo() {
    return logo == null ? ShownImage.none() : logo;
  }
}
