package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.StaffPins;
import dev.manish.dishpatch.identity.application.StaffPins.Person;
import dev.manish.dishpatch.identity.application.StaffPins.PinHolder;
import dev.manish.dishpatch.identity.application.StaffPins.PinSignIn;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.StaffApproval;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** PINs that staff enter on a paired till to work there as themselves (KAN-363). */
@RestController
public class StaffPinController {

  private final StaffPins pins;

  /**
   * Creates the controller.
   *
   * @param pins chooses and checks PINs
   */
  public StaffPinController(StaffPins pins) {
    this.pins = pins;
  }

  /**
   * Chooses the signed-in staff member's PIN.
   *
   * @param request the PIN
   * @param accessToken their token
   * @return an empty 204
   */
  @PutMapping("/api/v1/me/pin")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Choose the PIN you enter on the restaurant's tills")
  @ApiResponse(responseCode = "204", description = "The new PIN works; an earlier one doesn't")
  @ApiResponse(
      responseCode = "422",
      description = "The PIN can't be used. Choose a different one",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> choosePin(
      @Valid @RequestBody PinRequest request, @AuthenticationPrincipal Jwt accessToken) {
    pins.choose(UUID.fromString(accessToken.getSubject()), request.pin());
    return ResponseEntity.noContent().build();
  }

  /**
   * Signs a person in on the calling till with their PIN.
   *
   * @param request the PIN
   * @param accessToken the till's own token
   * @return the person and their token
   */
  @PostMapping("/api/v1/device/pin-sign-in")
  @PreAuthorize("hasRole('DEVICE_TILL')")
  @Operation(
      summary = "Sign a person in on this till with their PIN",
      description =
          "The token works for that person, with their role, at the till's location. When it"
              + " expires, ask for the PIN again. Five wrong PINs within 15 minutes answer 423"
              + " PIN_ENTRY_LOCKED until a manager unlocks the till.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PinSignInResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Nobody who works here has this PIN; the detail says how many tries are left",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "423",
      description = "Too many wrong PINs; a manager unlocks the till in the admin",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PinSignInResponse> signInWithPin(
      @Valid @RequestBody PinRequest request, @AuthenticationPrincipal Jwt accessToken) {
    PinSignIn signIn = pins.signIn(UUID.fromString(accessToken.getSubject()), request.pin());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new PinSignInResponse(
                signIn.token().value(),
                "Bearer",
                signIn.token().expiresAt(),
                TillPerson.of(signIn.person())));
  }

  /**
   * Who can enter a PIN on the calling till, so that it can go on without a connection.
   *
   * @param accessToken the till's own token
   * @return the people, by name
   */
  @GetMapping("/api/v1/device/staff")
  @PreAuthorize("hasRole('DEVICE_TILL')")
  @Operation(
      summary = "List who can enter a PIN on this till",
      description =
          "For working without a connection. No PIN is in the answer, nor anything to check one"
              + " against: a till keeps its own salted hash of each PIN that worked on it while"
              + " online, and drops it when the person is no longer listed or pinChangedAt is"
              + " later.")
  public List<PinHolderResponse> listTillStaff(@AuthenticationPrincipal Jwt accessToken) {
    return pins.holders(UUID.fromString(accessToken.getSubject())).stream()
        .map(PinHolderResponse::of)
        .toList();
  }

  /**
   * Gives the signed-in person leave to do one thing once, with a manager's PIN.
   *
   * @param request what, and the manager's PIN
   * @param accessToken the token the person got for their own PIN
   * @return the approval
   */
  @PostMapping("/api/v1/device/approvals")
  // Only someone who entered their PIN on a till: any other token names no device.
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      summary = "Get a manager's approval for one action, with their PIN",
      description =
          "Send the approval's id with the action within five minutes. It works once, for the"
              + " person who asked, the action, the order and the amount it names.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = ApprovalResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Nobody who works here has this PIN; the detail says how many tries are left",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "423",
      description = "Too many wrong PINs; a manager unlocks the till in the admin",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ApprovalResponse> approveAction(
      @Valid @RequestBody ApprovalRequest request, @AuthenticationPrincipal Jwt accessToken) {
    StaffApproval approval =
        pins.approve(
            new StaffApproval.Request(
                request.action(),
                Optional.ofNullable(request.orderId()),
                Optional.ofNullable(request.amount()),
                UUID.fromString(accessToken.getSubject()),
                UUID.fromString(accessToken.getClaimAsString(AccessTokenIssuer.DEVICE_CLAIM))),
            request.pin());
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(new ApprovalResponse(approval.getId(), approval.getExpiresAt()));
  }

  /**
   * A PIN.
   *
   * @param pin four to six digits
   */
  public record PinRequest(@NotNull @Pattern(regexp = "[0-9]{4,6}") String pin) {

    @Override
    public String toString() {
      return "PinRequest[]";
    }
  }

  /**
   * Someone who works on a till.
   *
   * @param id the user
   * @param name the name people read
   * @param role their staff role
   */
  public record TillPerson(UUID id, String name, Role role) {

    static TillPerson of(Person person) {
      return new TillPerson(person.id(), person.name(), person.role());
    }
  }

  /**
   * A person signed in on a till.
   *
   * @param accessToken the bearer token for what they do there
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   * @param person who signed in
   */
  public record PinSignInResponse(
      String accessToken, String tokenType, Instant expiresAt, TillPerson person) {

    @Override
    public String toString() {
      return "PinSignInResponse[expiresAt=" + expiresAt + "]";
    }
  }

  /**
   * Someone who can enter a PIN on a till.
   *
   * @param id the user
   * @param name the name people read
   * @param role their staff role
   * @param pinChangedAt when they last chose their PIN
   */
  public record PinHolderResponse(UUID id, String name, Role role, Instant pinChangedAt) {

    static PinHolderResponse of(PinHolder holder) {
      Person person = holder.person();
      return new PinHolderResponse(
          person.id(), person.name(), person.role(), holder.pinChangedAt());
    }
  }

  /**
   * What a manager is asked to approve.
   *
   * @param action what the person wants to do
   * @param orderId the order it is about, or absent
   * @param amount the money it is about, or absent for {@code CANCEL_ORDER} and a drawer opened for
   *     no sale
   * @param pin the manager's or owner's PIN
   */
  public record ApprovalRequest(
      @NotNull ApprovedAction action,
      UUID orderId,
      @Schema(
              type = "string",
              example = "5.00",
              description =
                  "The money it is about, which the action must then match: what a discount takes"
                      + " off, the cash paid out of the drawer, or the cash counted when it is"
                      + " closed. A percent off is rounded down to the cent. Leave it out for"
                      + " CANCEL_ORDER and to open the drawer for no sale")
          @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "[0-9]{4,6}") String pin) {

    @Override
    public String toString() {
      return "ApprovalRequest[action=%s, orderId=%s, amount=%s]".formatted(action, orderId, amount);
    }
  }

  /**
   * An approval.
   *
   * @param id what to send with the action
   * @param expiresAt when it stops working unused
   */
  public record ApprovalResponse(UUID id, Instant expiresAt) {}
}
