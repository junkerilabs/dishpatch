package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads names from the user and operator tables. */
@Service
@Transactional(readOnly = true)
class AccountNameLookup implements AccountNames {

  private final UserRepository users;
  private final OperatorRepository operators;

  AccountNameLookup(UserRepository users, OperatorRepository operators) {
    this.users = users;
    this.operators = operators;
  }

  @Override
  public Optional<String> ofUser(UUID userId) {
    return users.findById(userId).map(User::getName);
  }

  @Override
  public Optional<String> ofOperator(UUID operatorId) {
    return operators.findById(operatorId).map(Operator::getName);
  }
}
