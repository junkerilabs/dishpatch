package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCardSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Whether the current tenant sells gift cards. */
public interface GiftCardSettingsRepository extends Repository<GiftCardSettings, UUID> {

  /**
   * Saves the settings and writes them now.
   *
   * @param settings the settings
   * @return the saved row
   */
  GiftCardSettings saveAndFlush(GiftCardSettings settings);

  /**
   * The tenant's settings.
   *
   * @return them, or empty when no owner decided yet
   */
  @Query("select s from GiftCardSettings s")
  Optional<GiftCardSettings> find();
}
