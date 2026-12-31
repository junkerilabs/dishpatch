package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.TenantMailSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves restaurants' SMTP accounts, always for the tenant bound to the caller. */
public interface TenantMailSettingsRepository extends Repository<TenantMailSettings, UUID> {

  /**
   * Saves the current tenant's SMTP account and writes it now, so its new version is known.
   *
   * @param settings the account
   * @return the saved row
   */
  TenantMailSettings saveAndFlush(TenantMailSettings settings);

  /**
   * Removes the current tenant's SMTP account.
   *
   * @param settings the account
   */
  void delete(TenantMailSettings settings);

  /**
   * Finds the current tenant's SMTP account. The query names no tenant: Hibernate filters it to the
   * bound tenant, and there is at most one row per tenant.
   *
   * @return the account, or empty when the tenant has none
   */
  @Query("select s from TenantMailSettings s")
  Optional<TenantMailSettings> findForCurrentTenant();
}
