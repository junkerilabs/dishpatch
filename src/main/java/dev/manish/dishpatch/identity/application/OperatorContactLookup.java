package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OperatorContacts;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the active operators from the operator table. */
@Service
@Transactional(readOnly = true)
public class OperatorContactLookup implements OperatorContacts {

  private final OperatorRepository operators;

  /**
   * Creates the lookup.
   *
   * @param operators the operator table
   */
  public OperatorContactLookup(OperatorRepository operators) {
    this.operators = operators;
  }

  @Override
  public List<UUID> activeOperatorIds() {
    return operators.findByStatus(UserStatus.ACTIVE).stream().map(Operator::getId).toList();
  }

  @Override
  public Optional<OperatorContact> activeOperator(UUID operatorId) {
    return operators
        .findById(operatorId)
        .filter(operator -> operator.getStatus() == UserStatus.ACTIVE)
        .map(operator -> new OperatorContact(operator.getEmail(), operator.getName()));
  }
}
