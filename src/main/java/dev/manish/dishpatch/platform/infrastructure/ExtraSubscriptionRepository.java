package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraSubscription;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** The bound tenant's extras (KAN-412). */
public interface ExtraSubscriptionRepository extends Repository<ExtraSubscription, UUID> {

  /**
   * Saves an extra and writes it now, so two operators cannot turn it on at once.
   *
   * @param subscription the extra
   * @return the saved row
   */
  ExtraSubscription saveAndFlush(ExtraSubscription subscription);

  /**
   * An extra at a location, or of the whole restaurant.
   *
   * @param extra the extra
   * @param locationId the location, or {@code null} for the whole restaurant
   * @return the row, or empty when it was never turned on
   */
  Optional<ExtraSubscription> findByExtraAndLocationId(Extra extra, UUID locationId);

  /**
   * Pages every extra the restaurant has or had.
   *
   * @param pageable the page and order
   * @return one page
   */
  Page<ExtraSubscription> findAll(Pageable pageable);
}
