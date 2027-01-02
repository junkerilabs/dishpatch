package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.OfferConsent;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Who agreed to the bound restaurant's offers (KAN-514). */
public interface OfferConsentRepository extends Repository<OfferConsent, UUID> {

  /**
   * Saves a choice and writes it at once, so a clash with another first choice shows here.
   *
   * @param consent the choice
   * @return the saved row
   */
  OfferConsent saveAndFlush(OfferConsent consent);

  /**
   * Finds the choice at an address.
   *
   * @param email the address in lower case
   * @return the choice, or empty when nobody there ever agreed
   */
  Optional<OfferConsent> findByEmail(String email);

  /**
   * Counts those who want offers.
   *
   * @return the count
   */
  long countByAgreedTrue();

  /**
   * Forgets a choice, when the customer deletes their account.
   *
   * @param consent the choice
   */
  void delete(OfferConsent consent);

  /** Writes what changed, so an address is free before another row takes it. */
  void flush();
}
