package dev.manish.dishpatch.platform.domain;

/** Whether a tenant's requests are served. Stored by name in {@code tenants.status}. */
public enum TenantStatus {

  /** Requests for the tenant are served. */
  ACTIVE,

  /** Requests for the tenant are refused with 403; its data is kept. */
  SUSPENDED,

  /** Closed for good; its records are kept, and no request reaches it. */
  ARCHIVED
}
