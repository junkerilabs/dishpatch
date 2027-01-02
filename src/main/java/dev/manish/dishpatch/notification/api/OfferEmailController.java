package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.OfferConsents;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.MaskedContact;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stopping a restaurant's offers by the link in one of them (KAN-514), without signing in. Mail
 * programs post to the same address when somebody presses their own "Unsubscribe" (RFC 8058).
 */
@RestController
@RequestMapping("/api/v1/offer-emails/links/{token}")
@PermitAll
public class OfferEmailController {

  private final OfferConsents consents;

  /**
   * Creates the controller.
   *
   * @param consents keeps who wants offers
   */
  public OfferEmailController(OfferConsents consents) {
    this.consents = consents;
  }

  /**
   * Stops the offers.
   *
   * @param token the token in the link
   * @return whose they were
   */
  @PostMapping("/stop")
  @Operation(
      operationId = "stopOfferEmails",
      summary = "Stop a restaurant's offers by the link in one of them",
      description =
          "Takes no body. Emails about orders go on. Stopping again changes nothing, and the links"
              + " of earlier offers keep working.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No email had this link",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public OfferChoiceResponse stopOfferEmails(@PathVariable @Size(max = 100) String token) {
    return new OfferChoiceResponse(MaskedContact.email(consents.chooseByLink(token, false)), false);
  }

  /**
   * Starts the offers again, for somebody who stopped them by mistake.
   *
   * @param token the token in the link
   * @return whose they are
   */
  @PostMapping("/restart")
  @Operation(
      operationId = "restartOfferEmails",
      summary = "Get a restaurant's offers again after stopping them by mistake")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No email had this link",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public OfferChoiceResponse restartOfferEmails(@PathVariable @Size(max = 100) String token) {
    return new OfferChoiceResponse(MaskedContact.email(consents.chooseByLink(token, true)), true);
  }

  /**
   * What somebody chose.
   *
   * @param email the address it is about, with most of the name hidden
   * @param wanted whether they get offers now
   */
  public record OfferChoiceResponse(
      @Schema(example = "m***@example.com") String email, boolean wanted) {}
}
