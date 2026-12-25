package dev.manish.dishpatch.shared.tenancy;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Why a request could not be tied to a tenant (ADR 0012, Tenant and caller). */
public enum TenancyErrorCode implements ErrorCode {

  /** The request names no tenant: no {@code X-Tenant} header and no registered domain. */
  TENANT_REQUIRED(HttpStatus.BAD_REQUEST, "Tenant required"),

  /** The header or host names a tenant that does not exist. */
  TENANT_NOT_FOUND(HttpStatus.NOT_FOUND, "Tenant not found"),

  /** The tenant exists but is suspended. */
  TENANT_SUSPENDED(HttpStatus.FORBIDDEN, "Tenant suspended"),

  /** An operator changes something of a tenant that is archived; it must be reactivated first. */
  TENANT_ARCHIVED(HttpStatus.CONFLICT, "Tenant archived"),

  /** The caller's access token belongs to a different tenant from the one the request names. */
  TENANT_MISMATCH(HttpStatus.FORBIDDEN, "Tenant mismatch");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  TenancyErrorCode(HttpStatus status, String title) {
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
