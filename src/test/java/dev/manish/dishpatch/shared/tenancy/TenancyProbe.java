package dev.manish.dishpatch.shared.tenancy;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A test-only tenant-owned entity on the test-only {@code tenancy_probes} table. */
@Entity
@Table(name = "tenancy_probes")
public class TenancyProbe extends TenantOwnedEntity {

  @Column(nullable = false)
  private String name;

  /** For Hibernate. */
  protected TenancyProbe() {}

  TenancyProbe(String name) {
    this.name = name;
  }

  String getName() {
    return name;
  }
}
