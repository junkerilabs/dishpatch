package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.EmailChoices;
import dev.manish.dishpatch.notification.application.OrderEmailSettings;
import dev.manish.dishpatch.notification.application.OrderEmailSettings.Versioned;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.SecurityErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which order status emails a location sends and where replies go (KAN-106), set by its owner or
 * its managers (BR-007), and whether a signed-in customer gets the optional updates.
 */
@RestController
public class OrderEmailSettingsController {

  private static final String LOCATION_PATH = "/api/v1/locations/{locationId}/email-settings";
  private static final String CUSTOMER_PATH = "/api/v1/me/email-preferences";

  private final OrderEmailSettings settings;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param settings reads and changes the settings
   * @param managedLocations the locations a manager manages
   */
  public OrderEmailSettingsController(
      OrderEmailSettings settings, ManagedLocations managedLocations) {
    this.settings = settings;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's order email settings.
   *
   * @param locationId the location
   * @param accessToken the signed-in owner or manager
   * @return the settings with their version
   */
  @GetMapping(LOCATION_PATH)
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "getLocationEmailSettings",
      summary = "Read which order emails a location sends")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(name = HttpHeaders.ETAG, description = "The settings' version, for a change"),
      content = @Content(schema = @Schema(implementation = LocationEmailSettingsResponse.class)))
  public ResponseEntity<LocationEmailSettingsResponse> getLocationEmailSettings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(settings.forStaff(staff(accessToken), locationId));
  }

  /**
   * Changes a location's order email settings.
   *
   * @param locationId the location
   * @param request the new settings
   * @param ifMatch the version the caller last read
   * @param accessToken the signed-in owner or manager
   * @return the settings with their new version
   */
  @PutMapping(LOCATION_PATH)
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "changeLocationEmailSettings",
      summary = "Choose which order emails a location sends and where replies go")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(name = HttpHeaders.ETAG, description = "The settings' version, for a change"),
      content = @Content(schema = @Schema(implementation = LocationEmailSettingsResponse.class)))
  public ResponseEntity<LocationEmailSettingsResponse> changeLocationEmailSettings(
      @PathVariable UUID locationId,
      @Valid @RequestBody LocationEmailSettingsRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        settings.change(
            staff(accessToken), locationId, IfMatch.require(ifMatch), request.choice()));
  }

  /**
   * The signed-in customer's choices about optional emails. The one about offers goes by the
   * address, so it shows only once the customer confirmed that it is theirs.
   *
   * @param accessToken the signed-in customer
   * @return the choices
   */
  @GetMapping(CUSTOMER_PATH)
  @PreAuthorize("hasRole('CUSTOMER')")
  @Operation(
      operationId = "getEmailPreferences",
      summary = "Read which optional emails the signed-in customer gets")
  public EmailPreferences getEmailPreferences(@AuthenticationPrincipal Jwt accessToken) {
    return EmailPreferences.of(settings.choicesOf(customer(accessToken)), confirmed(accessToken));
  }

  /**
   * Turns the signed-in customer's order updates and the restaurant's offers on or off.
   * Confirmations and cancellations go out either way, unless the location's order emails are off.
   *
   * @param request the choices; offers left out stay as they are
   * @param accessToken the signed-in customer
   * @return the choices
   */
  @PutMapping(CUSTOMER_PATH)
  @PreAuthorize("hasRole('CUSTOMER')")
  @Operation(
      operationId = "changeEmailPreferences",
      summary = "Turn the signed-in customer's order updates and offers on or off")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "403",
      description = "EMAIL_NOT_VERIFIED: offers need a confirmed email address",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public EmailPreferences changeEmailPreferences(
      @Valid @RequestBody EmailPreferences request, @AuthenticationPrincipal Jwt accessToken) {
    boolean confirmed = confirmed(accessToken);
    if (request.marketingEmails() != null && !confirmed) {
      throw new DomainException(
          SecurityErrorCode.EMAIL_NOT_VERIFIED, "Confirm your email address first.");
    }
    return EmailPreferences.of(
        settings.choose(customer(accessToken), request.orderUpdates(), request.marketingEmails()),
        confirmed);
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static boolean confirmed(Jwt accessToken) {
    return Boolean.TRUE.equals(
        accessToken.getClaimAsBoolean(AccessTokenIssuer.EMAIL_VERIFIED_CLAIM));
  }

  private static UUID customer(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  private static ResponseEntity<LocationEmailSettingsResponse> respond(Versioned versioned) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(versioned.version()).formattedTag())
        .body(LocationEmailSettingsResponse.of(versioned.choice()));
  }

  /**
   * Which order emails a location sends.
   *
   * @param orderConfirmed when staff accept the order
   * @param orderReady when it is ready to pick up
   * @param orderOutForDelivery when it leaves for delivery
   * @param replyTo where customers' replies go; empty or absent for the sender's own address
   */
  public record LocationEmailSettingsRequest(
      @NotNull Boolean orderConfirmed,
      @NotNull Boolean orderReady,
      @NotNull Boolean orderOutForDelivery,
      @Email @Size(max = 254) String replyTo) {

    Choice choice() {
      return new Choice(
          orderConfirmed, orderReady, orderOutForDelivery, Optional.ofNullable(replyTo));
    }
  }

  /**
   * Which order emails a location sends.
   *
   * @param orderConfirmed when staff accept the order
   * @param orderReady when it is ready to pick up
   * @param orderOutForDelivery when it leaves for delivery
   * @param replyTo where customers' replies go; absent for the sender's own address
   */
  public record LocationEmailSettingsResponse(
      boolean orderConfirmed, boolean orderReady, boolean orderOutForDelivery, String replyTo) {

    static LocationEmailSettingsResponse of(Choice choice) {
      return new LocationEmailSettingsResponse(
          choice.orderConfirmed(),
          choice.orderReady(),
          choice.orderOutForDelivery(),
          choice.replyTo().orElse(null));
    }
  }

  /**
   * A signed-in customer's choices about optional emails.
   *
   * @param orderUpdates whether they get updates after the confirmation (accepted, ready, on its
   *     way); confirmations and cancellations go out either way
   * @param marketingEmails whether they agree to the restaurant's offers and news; off until they
   *     turn it on, kept as it is when a change leaves it out, and absent until they confirmed
   *     their address
   */
  public record EmailPreferences(@NotNull Boolean orderUpdates, Boolean marketingEmails) {

    static EmailPreferences of(EmailChoices choices, boolean confirmed) {
      return new EmailPreferences(
          choices.orderUpdates(), confirmed ? choices.marketingEmails() : null);
    }
  }
}
