package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.PaymentOnboarding;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's card payments setup through Stripe Connect (KAN-214, ADR 0019). Only the owner sets
 * it up: Stripe's onboarding collects the business's legal and bank details.
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}/payments")
@PreAuthorize("hasRole('OWNER')")
public class PaymentAccountController {

  private final PaymentOnboarding onboarding;

  /**
   * Creates the controller.
   *
   * @param onboarding the onboarding use cases
   */
  public PaymentAccountController(PaymentOnboarding onboarding) {
    this.onboarding = onboarding;
  }

  /**
   * Sends the owner to Stripe's hosted onboarding, creating the location's connected account the
   * first time. Each call gives a new single-use link; coming back from it does not mean onboarding
   * is finished, so read the account afterwards.
   *
   * @param locationId the location
   * @return where to send the owner
   */
  @PostMapping("/onboarding")
  @Operation(
      operationId = "startPaymentOnboarding",
      summary = "Start or continue a location's Stripe onboarding")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "There is no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "502",
      description = "Stripe did not answer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OnboardingLinkResponse startPaymentOnboarding(@PathVariable UUID locationId) {
    return OnboardingLinkResponse.of(onboarding.start(locationId));
  }

  /**
   * The location's connected account as Stripe reports it now.
   *
   * @param locationId the location
   * @return the account's status and what Stripe still needs
   */
  @GetMapping("/account")
  @Operation(operationId = "getPaymentAccount", summary = "Get a location's Stripe account status")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "There is no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "502",
      description = "Stripe did not answer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PaymentAccountResponse getPaymentAccount(@PathVariable UUID locationId) {
    return onboarding
        .account(locationId)
        .map(PaymentAccountResponse::of)
        .orElseGet(PaymentAccountResponse::notStarted);
  }

  /**
   * A link to Stripe's hosted onboarding.
   *
   * @param url where to send the owner; it works once
   * @param expiresAt when it stops working
   */
  public record OnboardingLinkResponse(URI url, Instant expiresAt) {

    static OnboardingLinkResponse of(OnboardingLink link) {
      return new OnboardingLinkResponse(link.url(), link.expiresAt());
    }
  }

  /**
   * Where a location's card payments setup stands.
   *
   * @param state the overall state
   * @param accountId Stripe's id for the connected account, or null before onboarding starts
   * @param chargesEnabled whether it can take card payments
   * @param payoutsEnabled whether Stripe can pay its balance out
   * @param detailsSubmitted whether the owner finished onboarding
   * @param requirementsDue what Stripe still needs, by Stripe's names for it
   * @param disconnectedAt when the account was disconnected from Dishpatch, or null
   */
  public record PaymentAccountResponse(
      PaymentAccountState state,
      String accountId,
      boolean chargesEnabled,
      boolean payoutsEnabled,
      boolean detailsSubmitted,
      List<String> requirementsDue,
      Instant disconnectedAt) {

    static PaymentAccountResponse notStarted() {
      return new PaymentAccountResponse(
          PaymentAccountState.NOT_STARTED, null, false, false, false, List.of(), null);
    }

    static PaymentAccountResponse of(PaymentAccount account) {
      PaymentAccount.AccountStatus status = account.status();
      return new PaymentAccountResponse(
          PaymentAccountState.of(account),
          account.getExternalId(),
          status.chargesEnabled(),
          status.payoutsEnabled(),
          status.detailsSubmitted(),
          status.requirementsDue(),
          account.disconnectedAt().orElse(null));
    }
  }

  /** Where a location's card payments setup stands. */
  public enum PaymentAccountState {
    /** Onboarding never started. */
    NOT_STARTED,
    /** The account exists but the owner has not finished Stripe's onboarding. */
    ONBOARDING,
    /** Onboarding is finished but Stripe does not let the account take payments yet. */
    RESTRICTED,
    /** The account takes card payments. */
    ACTIVE,
    /** The restaurant disconnected the account from Dishpatch. */
    DISCONNECTED;

    static PaymentAccountState of(PaymentAccount account) {
      if (account.disconnectedAt().isPresent()) {
        return DISCONNECTED;
      }
      PaymentAccount.AccountStatus status = account.status();
      if (status.chargesEnabled()) {
        return ACTIVE;
      }
      return status.detailsSubmitted() ? RESTRICTED : ONBOARDING;
    }
  }
}
