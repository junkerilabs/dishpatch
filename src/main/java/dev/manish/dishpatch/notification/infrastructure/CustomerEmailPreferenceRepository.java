package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.CustomerEmailPreference;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Customers' choices about optional emails (KAN-106), in the bound tenant. */
public interface CustomerEmailPreferenceRepository
    extends Repository<CustomerEmailPreference, UUID> {

  /**
   * Saves a customer's choice and writes it at once, so a clash with another first choice shows
   * here.
   *
   * @param preference the choice
   * @return the saved row
   */
  CustomerEmailPreference saveAndFlush(CustomerEmailPreference preference);

  /**
   * Finds a customer's choice.
   *
   * @param userId the customer
   * @return the choice, or empty when they kept the default
   */
  Optional<CustomerEmailPreference> findByUserId(UUID userId);

  /**
   * Forgets a customer's choice, when they delete their account.
   *
   * @param preference the choice
   */
  void delete(CustomerEmailPreference preference);
}
