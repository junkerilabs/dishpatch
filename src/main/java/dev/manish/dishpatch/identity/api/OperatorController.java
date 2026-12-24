package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.OperatorDirectory;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorProfile;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import java.time.Instant;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform's operators for the console (KAN-321): administrators list them, and every operator
 * reads their own account. {@link OperatorLifecycleController} holds the actions on one operator.
 */
@RestController
@RequestMapping(OperatorController.PATH)
public class OperatorController {

  static final String PATH = "/api/v1/platform/operators";

  private static final SortAllowlist SORTABLE =
      SortAllowlist.of("name", "email", "createdAt", "lastSignInAt");

  private final OperatorDirectory directory;

  OperatorController(OperatorDirectory directory) {
    this.directory = directory;
  }

  /**
   * Pages the operators.
   *
   * @param pageable the page and order
   * @return one page of operators
   */
  @GetMapping
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "listOperators", summary = "List the platform's operators")
  public PagedModel<OperatorResponse> listOperators(
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return new PagedModel<>(directory.list(SORTABLE.apply(pageable)).map(OperatorResponse::of));
  }

  /**
   * Reads the signed-in operator's own account.
   *
   * @param token the signed-in operator's token
   * @return their name, role and account state
   */
  @GetMapping("/me")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(operationId = "getCurrentOperator", summary = "Read the signed-in operator")
  public OperatorResponse getCurrentOperator(@AuthenticationPrincipal Jwt token) {
    return OperatorResponse.of(directory.get(operatorId(token)));
  }

  /**
   * Reads one operator.
   *
   * @param operatorId the operator
   * @return the operator
   */
  @GetMapping("/{operatorId}")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "getOperator", summary = "Read an operator")
  public OperatorResponse getOperator(@PathVariable UUID operatorId) {
    return OperatorResponse.of(directory.get(operatorId));
  }

  private static UUID operatorId(Jwt token) {
    return UUID.fromString(token.getSubject());
  }

  /**
   * An operator as the console shows them. It never holds a password or a secret.
   *
   * @param id the operator id
   * @param name the name people read
   * @param email the email they sign in with
   * @param role what they may do
   * @param status whether they may sign in
   * @param lockedUntil until when sign-in is refused after wrong passwords or codes, absent while
   *     they are not locked
   * @param authenticatorSetUp whether they confirmed an authenticator app
   * @param signedIn whether they have a live session
   * @param invitedAt when they were invited, absent once they chose a password
   * @param lastSignInAt their last sign-in, absent before the first
   * @param createdAt when they were added
   */
  public record OperatorResponse(
      UUID id,
      String name,
      String email,
      OperatorRole role,
      UserStatus status,
      Instant lockedUntil,
      boolean authenticatorSetUp,
      boolean signedIn,
      Instant invitedAt,
      Instant lastSignInAt,
      Instant createdAt) {

    static OperatorResponse of(OperatorProfile profile) {
      Operator operator = profile.operator();
      return new OperatorResponse(
          operator.getId(),
          operator.getName(),
          operator.getEmail(),
          operator.getRole(),
          operator.getStatus(),
          profile.lockedUntil().orElse(null),
          profile.authenticatorSetUp(),
          profile.signedIn(),
          operator.getInvitedAt().orElse(null),
          operator.getLastSignInAt().orElse(null),
          operator.getCreatedAt());
    }
  }
}
