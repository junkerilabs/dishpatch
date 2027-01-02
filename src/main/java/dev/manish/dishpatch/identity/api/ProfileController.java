package dev.manish.dishpatch.identity.api;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import dev.manish.dishpatch.identity.application.EmailChanges;
import dev.manish.dishpatch.identity.application.EmailVerifications;
import dev.manish.dishpatch.identity.application.Profiles;
import dev.manish.dishpatch.identity.application.Profiles.Changes;
import dev.manish.dishpatch.identity.application.Profiles.Profile;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.validation.Phone;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's own profile (KAN-63). Every signed-in user may read and change their own,
 * and only their own: the user comes from the access token, never from the path.
 */
@RestController
@RequestMapping("/api/v1/me")
@PreAuthorize("isAuthenticated()")
public class ProfileController {

  /** The JSON Merge Patch media type ADR 0012 sets for {@code PATCH}. */
  static final String MERGE_PATCH_JSON = "application/merge-patch+json";

  private final Profiles profiles;
  private final EmailChanges emailChanges;
  private final ManagedLocations managedLocations;
  private final EmailVerifications emailVerifications;

  /**
   * Creates the controller.
   *
   * @param profiles reads and changes profiles
   * @param emailChanges asks for an email change
   * @param managedLocations reads the locations a staff member or manager works at
   * @param emailVerifications sends a new verification link
   */
  public ProfileController(
      Profiles profiles,
      EmailChanges emailChanges,
      ManagedLocations managedLocations,
      EmailVerifications emailVerifications) {
    this.profiles = profiles;
    this.emailChanges = emailChanges;
    this.managedLocations = managedLocations;
    this.emailVerifications = emailVerifications;
  }

  /**
   * Reads the signed-in user's profile, with its {@code ETag} for a later update.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @return the profile
   */
  @GetMapping
  @Operation(summary = "Read the signed-in user's profile")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = ProfileResponse.class)))
  public ResponseEntity<ProfileResponse> getProfile(@AuthenticationPrincipal Jwt accessToken) {
    return respond(profiles.get(userId(accessToken)));
  }

  /**
   * Changes the signed-in user's profile with a JSON Merge Patch. A property left out keeps its
   * value. The email changes only through its own confirmed flow, so it is refused here like any
   * other unknown property.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param changes the properties to change
   * @return the changed profile, with its new {@code ETag}
   */
  @PatchMapping(consumes = MERGE_PATCH_JSON)
  @Operation(summary = "Change the signed-in user's profile")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = ProfileResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The profile changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ProfileResponse> updateProfile(
      @AuthenticationPrincipal Jwt accessToken,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ProfileChanges changes) {
    return respond(
        profiles.update(userId(accessToken), IfMatch.require(ifMatch), changes.toChanges()));
  }

  /**
   * Asks to change the sign-in email. A confirmation link goes to the new address, and the email
   * changes only when the user follows it. Answers 202 whether or not the new address already has
   * an account, and sends nothing in that case.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @param request the new address and the current password
   * @return an empty 202
   */
  @PostMapping("/email")
  @Operation(summary = "Ask to change the sign-in email")
  @ApiResponse(responseCode = "202", description = "Accepted")
  @ApiResponse(
      responseCode = "422",
      description = "The current password is wrong, or the address is the current one",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> changeEmail(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody ChangeEmailRequest request) {
    emailChanges.request(userId(accessToken), request.newEmail(), request.currentPassword());
    return ResponseEntity.accepted().build();
  }

  /**
   * Sends the signed-in user a new link to confirm their email address (KAN-241). Answers 202 in
   * every case, and sends nothing when the address is already confirmed or the account had its
   * hourly share of emails.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @return an empty 202
   */
  @PostMapping("/email/verification")
  @Operation(summary = "Send a new link to confirm the email address")
  @ApiResponse(responseCode = "202", description = "Accepted")
  public ResponseEntity<Void> resendVerification(@AuthenticationPrincipal Jwt accessToken) {
    emailVerifications.resend(userId(accessToken));
    return ResponseEntity.accepted().build();
  }

  /**
   * The signed-in user.
   *
   * @param accessToken the caller's access token
   * @return the user id, which is the token's subject
   */
  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * The 200 answer with the profile and its {@code ETag}.
   *
   * @param profile the profile
   * @return the response
   */
  private ResponseEntity<ProfileResponse> respond(Profile profile) {
    List<UUID> locations = managedLocations.of(profile.id()).stream().sorted().toList();
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(profile.version()).formattedTag())
        .body(ProfileResponse.from(profile, locations));
  }

  /**
   * The properties a user may change on their own profile, as a JSON Merge Patch. A class rather
   * than a record: Jackson calls a setter only for a property the patch contains, so a left-out
   * property is kept. An explicit {@code null} removes the phone, and is refused for the name.
   */
  public static final class ProfileChanges {

    @Size(max = 200) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

    @Phone
    @Schema(
        types = {"string", "null"},
        example = "+14155550100")
    private String phone;

    private boolean phoneGiven;

    /**
     * The new name.
     *
     * @return the name, or {@code null} when the patch leaves it out
     */
    public String getName() {
      return name;
    }

    /**
     * Sets the new name from the patch.
     *
     * @param name the name; {@code null} is refused
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
      this.name = name;
    }

    /**
     * The new phone number.
     *
     * @return the number, or {@code null} when the patch removes it or leaves it out
     */
    public String getPhone() {
      return phone;
    }

    /**
     * Sets the phone number from the patch.
     *
     * @param phone the number in E.164 form; {@code null} removes it
     */
    public void setPhone(String phone) {
      this.phone = phone;
      this.phoneGiven = true;
    }

    Changes toChanges() {
      return new Changes(name, phoneGiven, phone);
    }
  }

  /**
   * A request to change the sign-in email.
   *
   * @param newEmail the address to sign in with from now on
   * @param currentPassword the password the user signs in with now
   */
  public record ChangeEmailRequest(
      @NotBlank @Email @Size(max = 254) String newEmail,
      @NotBlank @Size(max = 1000) String currentPassword) {

    @Override
    public String toString() {
      return "ChangeEmailRequest[]";
    }
  }

  /**
   * The signed-in user's profile. It never carries the password hash, tokens, lockout state or
   * other internal fields.
   *
   * @param id the user id
   * @param email the sign-in email
   * @param emailVerified whether the user proved they own the email
   * @param name the name people read
   * @param phone the phone number in E.164 form, absent when they gave none
   * @param roles the roles the user holds, in a fixed order
   * @param managedLocationIds the locations a staff member or manager works at, sorted; empty for
   *     owners, who act at every location, and for customers
   * @param seesPay whether the user may see what people earn: an owner, or a manager whom an owner
   *     allows it
   */
  public record ProfileResponse(
      UUID id,
      String email,
      boolean emailVerified,
      String name,
      @Schema(example = "+14155550100") String phone,
      List<Role> roles,
      List<UUID> managedLocationIds,
      boolean seesPay) {

    /**
     * Copies a profile for the response.
     *
     * @param profile the profile
     * @param managedLocationIds the user's locations, sorted
     * @return the response body
     */
    static ProfileResponse from(Profile profile, List<UUID> managedLocationIds) {
      // skipcq: JAVA-W1035 a record with eight fields, not a class of static members
      return new ProfileResponse(
          profile.id(),
          profile.email(),
          profile.emailVerified(),
          profile.name(),
          profile.phone(),
          profile.roles(),
          managedLocationIds,
          profile.seesPay());
    }
  }
}
