package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraOffer;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** What each extra costs (KAN-412). */
public interface ExtraOfferRepository extends Repository<ExtraOffer, UUID> {

  /**
   * Saves an offer and writes it now, so its version is known.
   *
   * @param offer the offer
   * @return the saved offer
   */
  ExtraOffer saveAndFlush(ExtraOffer offer);

  /**
   * One extra's offer.
   *
   * @param extra the extra
   * @return the offer, which the migration made
   */
  ExtraOffer getByExtra(Extra extra);

  /**
   * Every extra's offer.
   *
   * @return one for each extra
   */
  @BoundedResult("one row for each extra there is")
  List<ExtraOffer> findAll();
}
