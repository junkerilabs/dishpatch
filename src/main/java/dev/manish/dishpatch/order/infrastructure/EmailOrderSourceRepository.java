package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.EmailOrderSource;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves what happens to each location's order emails. */
public interface EmailOrderSourceRepository extends Repository<EmailOrderSource, UUID> {

  /**
   * Saves one and writes it now.
   *
   * @param source the place
   * @return the saved row
   */
  EmailOrderSource saveAndFlush(EmailOrderSource source);

  /**
   * The places that were ever changed at a location.
   *
   * @param locationId the location
   * @return them; the others are off
   */
  @BoundedResult("at most one for each of three places")
  List<EmailOrderSource> findByLocationId(UUID locationId);
}
