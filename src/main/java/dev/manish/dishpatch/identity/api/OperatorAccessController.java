package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.OperatorSecondStepController.CodeRequest;
import dev.manish.dishpatch.identity.application.OperatorAccess;
import dev.manish.dishpatch.identity.application.OperatorAccess.Handover;
import dev.manish.dishpatch.identity.application.OperatorAccess.Visit;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * A platform operator works inside one restaurant for up to an hour (KAN-349). They start from the
 * platform routes with an authenticator code entered just now, then call the restaurant's own
 * endpoints, with its {@code X-Tenant} header and the token this returns. The token is not a
 * cookie, so nothing else in the browser sends it.
 */
@RestController
public class OperatorAccessController {

  /** The operator's own session, on the restaurant's routes. */
  static final String PATH = "/api/v1/operator-access";

  private final OperatorAccess access;
  private final TenantDirectory tenants;

  OperatorAccessController(OperatorAccess access, TenantDirectory tenants) {
    this.access = access;
    this.tenants = tenants;
  }

  /**
   * Starts working inside a restaurant.
   *
   * @param tenantId the restaurant
   * @param request why
   * @param operator the signed-in operator's token
   * @return the token for the restaurant's endpoints
   */
  @PostMapping("/api/v1/platform/tenants/{tenantId}/operator-access")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "startOperatorAccess",
      summary = "Start working inside a tenant for an hour",
      description =
          "Needs an authenticator code entered just now, and a reason, which the tenant's owner"
              + " reads in their audit log. Send the token to the tenant's own endpoints, with its"
              + " slug in X-Tenant. It stops working after an hour, when the operator leaves or"
              + " signs out, and when their account or the tenant changes.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OperatorAccessResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description =
          "STEP_UP_REQUIRED: enter a fresh authenticator code first. TENANT_SUSPENDED: the tenant"
              + " is suspended",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "TENANT_ARCHIVED: the tenant is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OperatorAccessResponse> startOperatorAccess(
      @PathVariable UUID tenantId,
      @Valid @RequestBody StartOperatorAccessRequest request,
      @AuthenticationPrincipal Jwt operator) {
    return token(
        tenants.within(
            tenantId,
            () -> {
              if (!tenants.isServed(tenantId)) {
                throw new DomainException(
                    TenancyErrorCode.TENANT_SUSPENDED, "This tenant is suspended.");
              }
              return access.start(
                  operatorId(operator),
                  request.reason(),
                  operator.getClaimAsInstant(AccessTokenIssuer.AUTH_TIME_CLAIM));
            }));
  }

  /**
   * Checks a fresh authenticator code, which refunds, cancels and deletes need within the last few
   * minutes. The access still ends when it would have.
   *
   * @param operator the operator's token inside the restaurant
   * @param request the code from the app
   * @return a token that shows the code was just entered
   */
  @PostMapping(PATH + "/step-up")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "stepUpOperatorAccess",
      summary = "Enter a fresh authenticator code while working inside a tenant",
      description =
          "Answers a new token for the same access, which ends when it would have. Use it in place"
              + " of the earlier one.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OperatorAccessResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "INVALID_SECOND_FACTOR_CODE: the code is wrong or was used already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<OperatorAccessResponse> stepUpOperatorAccess(
      @AuthenticationPrincipal Jwt operator, @Valid @RequestBody CodeRequest request) {
    return token(access.stepUp(operatorId(operator), sessionId(operator), request.code()));
  }

  /**
   * Who is working inside the restaurant and until when, which the restaurant's admin shows.
   *
   * @param operator the operator's token inside the restaurant
   * @return the operator's name and role, and when the access ends
   */
  @GetMapping(PATH)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "getOperatorAccess",
      summary = "Read who is working inside the tenant and until when")
  @ApiResponse(responseCode = "200", description = "OK")
  public OperatorVisitResponse getOperatorAccess(@AuthenticationPrincipal Jwt operator) {
    Visit visit = access.visit(operatorId(operator), sessionId(operator));
    return new OperatorVisitResponse(visit.operatorName(), visit.role(), visit.expiresAt());
  }

  /**
   * Gives an operator a code that opens the restaurant's admin in the same access.
   *
   * @param operator the operator's token inside the restaurant
   * @return the code
   */
  @PostMapping(PATH + "/handover")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "handOverOperatorAccess",
      summary = "Get a code that opens the tenant's admin",
      description =
          "Works once, for a minute; a new code replaces the last one. Give it to the admin's"
              + " window with postMessage, addressed to the admin's exact origin, never in an"
              + " address. What the operator then reaches in the admin goes by their role.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OperatorHandoverResponse.class)))
  public ResponseEntity<OperatorHandoverResponse> handOverOperatorAccess(
      @AuthenticationPrincipal Jwt operator) {
    Handover handover =
        access.handOver(
            operatorId(operator),
            sessionId(operator),
            operator.getClaimAsInstant(AccessTokenIssuer.AUTH_TIME_CLAIM));
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new OperatorHandoverResponse(handover.code(), handover.expiresAt()));
  }

  /**
   * Opens the restaurant's admin with a code from the console.
   *
   * @param request the code
   * @return a token of the access the code came from
   */
  @PostMapping("/api/v1/auth/operator-access")
  @PermitAll
  @Operation(
      operationId = "takeOverOperatorAccess",
      summary = "Open the tenant's admin with an operator's code",
      description =
          "Answers a token of the access the code came from, which ends when it would have:"
              + " leaving the tenant in the console ends it here too, and the other way round.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OperatorAccessResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "INVALID_HANDOVER_CODE: the code is unknown, too old or was used already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<OperatorAccessResponse> takeOverOperatorAccess(
      @Valid @RequestBody TakeOverRequest request) {
    return token(access.takeOver(request.code()));
  }

  /**
   * Leaves the restaurant; the token stops working.
   *
   * @param operator the operator's token inside the restaurant
   * @return no content
   */
  @DeleteMapping(PATH)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(operationId = "endOperatorAccess", summary = "Stop working inside a tenant")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> endOperatorAccess(@AuthenticationPrincipal Jwt operator) {
    access.leave(operatorId(operator), sessionId(operator));
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<OperatorAccessResponse> token(IssuedAccessToken token) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new OperatorAccessResponse(token.value(), "Bearer", token.expiresAt()));
  }

  private static UUID operatorId(Jwt operator) {
    return UUID.fromString(operator.getSubject());
  }

  private static UUID sessionId(Jwt operator) {
    return UUID.fromString(operator.getClaimAsString(AccessTokenIssuer.ACCESS_SESSION_CLAIM));
  }

  /**
   * Why an operator goes into a restaurant.
   *
   * @param reason the reason, which the restaurant's owner can read
   */
  public record StartOperatorAccessRequest(
      @Schema(example = "The owner asked for help") @NotBlank @Size(max = 300) String reason) {}

  /**
   * Access to one restaurant.
   *
   * @param accessToken the bearer token for the restaurant's endpoints
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access ends; it can't be made longer
   */
  public record OperatorAccessResponse(String accessToken, String tokenType, Instant expiresAt) {

    @Override
    public String toString() {
      return "OperatorAccessResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * The operator inside the restaurant.
   *
   * @param operatorName their name
   * @param role what they may do
   * @param expiresAt when the access ends; it can't be made longer
   */
  public record OperatorVisitResponse(String operatorName, OperatorRole role, Instant expiresAt) {}

  /**
   * A code that opens the restaurant's admin.
   *
   * @param code the code, which works once
   * @param expiresAt when it stops working
   */
  public record OperatorHandoverResponse(String code, Instant expiresAt) {

    @Override
    public String toString() {
      return "OperatorHandoverResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * The code an operator opens the restaurant's admin with.
   *
   * @param code the code from the console
   */
  public record TakeOverRequest(
      @Schema(description = "The code from the console") @NotBlank @Size(max = 100) String code) {

    @Override
    public String toString() {
      return "TakeOverRequest[]";
    }
  }
}
