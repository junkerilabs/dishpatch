package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Locations' Stripe connected accounts in the current tenant (KAN-214). */
public interface PaymentAccountRepository extends Repository<PaymentAccount, UUID> {

  /**
   * Saves an account and writes it now, so a second account for the same location fails here.
   *
   * @param account the account
   * @return the saved account
   */
  PaymentAccount saveAndFlush(PaymentAccount account);

  /**
   * A location's account.
   *
   * @param locationId the location
   * @return its account, or empty before onboarding starts
   */
  Optional<PaymentAccount> findByLocationId(UUID locationId);

  /**
   * The accounts the restaurant has not disconnected.
   *
   * @return one per location that started taking cards, in no particular order
   */
  @BoundedResult("one for each location of a restaurant")
  List<PaymentAccount> findByDisconnectedAtIsNull();
}
