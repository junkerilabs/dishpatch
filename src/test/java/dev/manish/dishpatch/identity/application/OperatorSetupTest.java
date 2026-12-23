package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

class OperatorSetupTest {

  private final OperatorRepository operators = mock(OperatorRepository.class);
  private final OperatorSetup setup =
      new OperatorSetup(
          operators,
          mock(PasswordPolicy.class),
          NoOpPasswordEncoder.getInstance(),
          mock(ApplicationEventPublisher.class));

  private Operator saved;

  @BeforeEach
  void saveKeepsTheOperator() {
    Operator stored = mock(Operator.class);
    given(stored.getId()).willReturn(UUID.randomUUID());
    given(operators.saveAndFlush(any()))
        .willAnswer(call -> {
          saved = call.getArgument(0, Operator.class);
          return stored;
        });
  }

  @Test
  void firstOperator_isAnAdministrator() {
    given(operators.existsBy()).willReturn(false);

    assertThat(create(null).getRole()).isEqualTo(OperatorRole.ADMIN);
  }

  @Test
  void laterOperator_getsTheLeastRoleUnlessOneIsGiven() {
    given(operators.existsBy()).willReturn(true);

    assertThat(create(null).getRole()).isEqualTo(OperatorRole.SUPPORT);
    assertThat(create(OperatorRole.BILLING).getRole()).isEqualTo(OperatorRole.BILLING);
  }

  private Operator create(OperatorRole role) {
    setup.create(TestData.email(), TestData.fullName(), TestData.password(), true, role);
    return saved;
  }
}
