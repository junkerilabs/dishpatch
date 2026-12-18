package dev.manish.dishpatch.shared.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/**
 * The base of every entity that belongs to one tenant.
 *
 * <p>Hibernate's {@link TenantId} does the isolation: every HQL, JPQL and Criteria query on the
 * entity is filtered to the tenant bound in {@link
 * dev.manish.dishpatch.shared.tenancy.TenantContext}, and a new row is stamped with that tenant on
 * insert. Native SQL is not filtered and has to bind the tenant itself (KAN-52). There is no
 * accessor: a loaded row always belongs to the current tenant, and Hibernate refuses to save a row
 * under another tenant, so a row's tenant never changes. Entities that belong to no tenant extend
 * {@link AuditedEntity} and say why with {@link GlobalEntity}; the architecture tests allow nothing
 * else.
 */
@MappedSuperclass
public abstract class TenantOwnedEntity extends AuditedEntity {

  @TenantId
  @Column(name = "tenant_id", nullable = false, updatable = false)
  private UUID tenantId; // skipcq: JAVA-E1065 set by Hibernate from the current tenant on insert

  /** For subclasses and for Hibernate, which creates instances when it loads rows. */
  protected TenantOwnedEntity() {}
}
