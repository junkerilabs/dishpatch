package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Operator;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Platform operators' accounts (KAN-154). */
public interface OperatorRepository extends Repository<Operator, UUID> {

  /**
   * Saves an operator and writes it now, so a taken email is reported here.
   *
   * @param operator the operator
   * @return the saved operator
   */
  Operator saveAndFlush(Operator operator);

  /**
   * Finds an operator.
   *
   * @param id the operator id
   * @return the operator, or empty
   */
  Optional<Operator> findById(UUID id);

  /**
   * Finds an operator by the email they sign in with.
   *
   * @param email the normalized email
   * @return the operator, or empty
   */
  Optional<Operator> findByEmail(String email);

  /**
   * Whether any operator exists, for setting up the first one.
   *
   * @return {@code true} when there is at least one
   */
  boolean existsBy();
}
