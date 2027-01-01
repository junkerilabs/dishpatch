package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.PushRegistrations;
import dev.manish.dishpatch.notification.domain.PhoneApp;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Registers the phones that get messages (KAN-371, KAN-414). An app does so after its person
 * allowed messages, each time it starts, since the push service may give it another token, and
 * removes the phone when they sign out. A guest's phone follows the one order whose private link it
 * has.
 */
@RestController
public class PushPhoneController {

  private static final String MINE = "/api/v1/me/phones";
  private static final String ORDERS = "/api/v1/orders/lookup/{token}/phones";

  /** The pattern of what Expo's push service calls a phone. It is no secret itself. */
  private static final String WRITTEN_BY_EXPO = "Expo(nent)?PushToken\\[[\\w:-]{1,200}\\]";

  private final PushRegistrations registrations;

  /**
   * Creates the controller.
   *
   * @param registrations the phones that get messages
   */
  public PushPhoneController(PushRegistrations registrations) {
    this.registrations = registrations;
  }

  /**
   * Registers the phone the caller is signed in on. A phone someone else was signed in on becomes
   * the caller's.
   *
   * @param request the app and its token
   * @param accessToken the signed-in person
   * @return the phone's id
   */
  @PostMapping(MINE)
  @PreAuthorize("hasAnyRole('CUSTOMER', 'STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "registerPhone",
      summary = "Get messages on the phone the caller is signed in on")
  @ApiResponse(responseCode = "200", description = "OK")
  public RegisteredPhone registerPhone(
      @Valid @RequestBody PhoneRequest request, @AuthenticationPrincipal Jwt accessToken) {
    return new RegisteredPhone(
        registrations.register(person(accessToken), request.app(), request.pushToken()));
  }

  /**
   * Registers a guest's phone for the one order their link opens.
   *
   * @param token the token from the order's link
   * @param request the app's token
   * @return the phone's id
   */
  @PostMapping(ORDERS)
  @PermitAll
  @Operation(
      operationId = "followGuestOrder",
      summary = "Get messages about a guest's order on their phone, by the order's link")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public RegisteredPhone followGuestOrder(
      @PathVariable @Size(max = 100) String token, @Valid @RequestBody GuestPhoneRequest request) {
    return new RegisteredPhone(registrations.follow(token, request.pushToken()));
  }

  /**
   * Stops messages to a phone. Its id is random and only the app on it got it, so whoever names it
   * may: an app that lost its connection at sign-out still removes the phone later, when nobody is
   * signed in. A phone that is gone already is no error.
   *
   * @param phoneId the phone
   */
  @DeleteMapping("/api/v1/phones/{phoneId}")
  @PermitAll
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "removePhone", summary = "Stop messages to a phone, by its id")
  @ApiResponse(responseCode = "204", description = "No Content")
  @RateLimitedResponse
  public void removePhone(@PathVariable UUID phoneId) {
    registrations.remove(phoneId);
  }

  private static UUID person(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * A phone to send messages to.
   *
   * @param app which app is on it; each app gets only its own messages
   * @param pushToken the token Expo's push service gave the app
   */
  public record PhoneRequest(
      @NotNull PhoneApp app, @NotNull @Pattern(regexp = WRITTEN_BY_EXPO) String pushToken) {

    /** Leaves out the token, which is enough to write to the phone. */
    @Override
    public String toString() {
      return "PhoneRequest[app=%s]".formatted(app);
    }
  }

  /**
   * A guest's phone, with the restaurant's own app.
   *
   * @param pushToken the token Expo's push service gave the app
   */
  public record GuestPhoneRequest(@NotNull @Pattern(regexp = WRITTEN_BY_EXPO) String pushToken) {

    /** Leaves out the token, which is enough to write to the phone. */
    @Override
    public String toString() {
      return "GuestPhoneRequest[]";
    }
  }

  /**
   * A phone that gets messages.
   *
   * @param id what to remove it with
   */
  public record RegisteredPhone(UUID id) {}
}
