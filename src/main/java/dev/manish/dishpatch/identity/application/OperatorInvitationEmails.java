package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OperatorInvitationMail;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Issues a new operator's invitation link when its email task runs (KAN-321), so the token never
 * lands in the task table. A retried or resent email replaces the link before it.
 */
public class OperatorInvitationEmails {

  private final OperatorRepository operators;
  private final OperatorInvitationProperties properties;
  private final Clock clock;

  /**
   * Creates the builder.
   *
   * @param operators the operator table, which holds the link's token hash
   * @param properties the console page and how long a link works
   * @param clock the time source
   */
  public OperatorInvitationEmails(
      OperatorRepository operators, OperatorInvitationProperties properties, Clock clock) {
    this.operators = operators;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Issues a link and builds its email.
   *
   * @param operatorId the invited operator
   * @return the email, or empty when they are gone, disabled or chose a password already
   */
  @Transactional
  public Optional<OperatorInvitationMail> issue(UUID operatorId) {
    return operators
        .findLockedById(operatorId)
        .filter(operator -> operator.getStatus() == UserStatus.ACTIVE)
        .filter(operator -> operator.getInvitedAt().isPresent())
        .map(this::newLink);
  }

  private OperatorInvitationMail newLink(Operator operator) {
    String token = OpaqueTokens.generate();
    Instant expiresAt = clock.instant().plus(properties.tokenTimeToLive());
    operator.issueInvitation(OpaqueTokens.hash(token), expiresAt);
    return new OperatorInvitationMail(
        operator.getEmail(),
        operator.getName(),
        operator.getRole().name().toLowerCase(Locale.ROOT),
        operator.getLastSignInAt().isPresent(),
        UriComponentsBuilder.fromUri(Objects.requireNonNull(properties.url(), "url"))
            .queryParam("token", token)
            .build()
            .toUriString(),
        expiresAt);
  }
}
