package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Errors from tenants (KAN-156), their domains (KAN-158), design requests (KAN-312) and archived
 * records (KAN-188).
 */
public enum TenantErrorCode implements ErrorCode {

  /** Another tenant already has the slug. */
  TENANT_SLUG_TAKEN(HttpStatus.CONFLICT, "Tenant slug already used"),

  /** The tenant's status does not allow the change, such as suspending an archived tenant. */
  TENANT_STATUS_CONFLICT(HttpStatus.CONFLICT, "Tenant status does not allow this"),

  /** The domain is not a valid host name of at least two labels. */
  TENANT_DOMAIN_INVALID(HttpStatus.BAD_REQUEST, "Domain not valid"),

  /** Another tenant, or this one, already has the domain. */
  TENANT_DOMAIN_TAKEN(HttpStatus.CONFLICT, "Domain already used"),

  /** The tenant has the most domains it may have. */
  TENANT_DOMAIN_LIMIT_REACHED(HttpStatus.CONFLICT, "Domain limit reached"),

  /** No TXT record holding the domain's verification token was found. */
  TENANT_DOMAIN_NOT_VERIFIED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Domain verification record not found"),

  /** The restaurant's app has an id in the stores already, and the stores never let it change. */
  TENANT_APP_ID_FIXED(HttpStatus.CONFLICT, "App id already chosen"),

  /** Another restaurant's app already has the id. */
  TENANT_APP_ID_TAKEN(HttpStatus.CONFLICT, "App id already used"),

  /** The restaurant has the most open design requests it may have. */
  DESIGN_REQUEST_LIMIT_REACHED(HttpStatus.CONFLICT, "Design request limit reached"),

  /** Something an archived record names, such as its location, was deleted since. */
  ARCHIVED_RECORD_NOT_RESTORABLE(HttpStatus.CONFLICT, "Archived record cannot be restored");

  private final HttpStatus status;
  private final String title;

  TenantErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  @Override
  public HttpStatus status() {
    return status;
  }

  @Override
  public String title() {
    return title;
  }
}
