package dev.manish.dishpatch.identity;

import java.util.Optional;
import java.util.UUID;

/**
 * The names behind the account ids other modules record, such as who last changed a restaurant's
 * website design (KAN-311). Identity owns the accounts and implements this.
 */
public interface AccountNames {

  /**
   * The name of one of the bound tenant's users.
   *
   * @param userId the user
   * @return the name, or empty when the tenant has no such user
   */
  Optional<String> ofUser(UUID userId);

  /**
   * The name of a platform operator. For operators only: a restaurant's staff are not told it, but
   * for its owner, who reads in their audit log who worked inside the restaurant (KAN-349).
   *
   * @param operatorId the operator
   * @return the name, or empty when there is no such operator
   */
  Optional<String> ofOperator(UUID operatorId);
}
