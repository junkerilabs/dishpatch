package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.StaffSignInSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Restaurants' sign-in rules for their staff (KAN-182). */
public interface StaffSignInSettingsRepository extends Repository<StaffSignInSettings, UUID> {

  /**
   * Saves the current tenant's rules.
   *
   * @param settings the rules
   * @return the saved rules
   */
  StaffSignInSettings save(StaffSignInSettings settings);

  /**
   * Saves the current tenant's rules and writes them now, so what follows sees them.
   *
   * @param settings the rules
   * @return the saved rules
   */
  StaffSignInSettings saveAndFlush(StaffSignInSettings settings);

  /**
   * The current tenant's rules. The query names no tenant: Hibernate filters it to the bound one,
   * and there is at most one row per tenant.
   *
   * @return the rules, or empty while the restaurant never chose
   */
  @Query("select s from StaffSignInSettings s")
  Optional<StaffSignInSettings> findForCurrentTenant();
}
