package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from managing tenants (KAN-156). */
public enum TenantErrorCode implements ErrorCode {

  /** Another tenant already has the slug. */
  TENANT_SLUG_TAKEN(HttpStatus.CONFLICT, "Tenant slug already used"),

  /** The tenant's status does not allow the change, such as suspending an archived tenant. */
  TENANT_STATUS_CONFLICT(HttpStatus.CONFLICT, "Tenant status does not allow this");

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
