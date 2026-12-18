package dev.manish.dishpatch.support;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Two active tenants for isolation tests: give both the same data, then prove that each sees only
 * its own.
 *
 * @param owner the tenant whose data a test reads or changes
 * @param other the tenant that must never see or change it
 */
public record TwoTenants(Tenant owner, Tenant other) {

  /**
   * Saves two tenants whose slugs start with the given prefix.
   *
   * @param tenants the repository to save them with
   * @param prefix a prefix unique to the test, such as its class name in kebab case
   * @return the saved tenants
   */
  public static TwoTenants create(TenantRepository tenants, String prefix) {
    return new TwoTenants(
        tenants.save(new Tenant(prefix + "-owner", "Owner of " + prefix)),
        tenants.save(new Tenant(prefix + "-other", "Other of " + prefix)));
  }

  /**
   * Runs work with the given tenant bound, as a request or job for it would.
   *
   * @param tenant the tenant to act for
   * @param work what to run
   * @param <T> the result type
   * @return what the work returned
   */
  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public static <T> T as(Tenant tenant, Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      return work.get();
    }
  }

  /**
   * Runs the same seeding for both tenants, so each owns an identical copy of the data.
   *
   * @param seed creates the data for the bound tenant and returns the id of the row a test reads
   * @return the id each tenant got, owner first
   */
  public UUID[] seedBoth(Supplier<UUID> seed) {
    return new UUID[] {as(owner, seed), as(other, seed)};
  }
}
