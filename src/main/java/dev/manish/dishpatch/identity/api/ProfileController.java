package dev.manish.dishpatch.identity.api;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import dev.manish.dishpatch.identity.application.Profiles;
import dev.manish.dishpatch.identity.application.Profiles.Profile;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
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

  /**
   * Creates the controller.
   *
   * @param profiles reads and changes profiles
   */
  public ProfileController(Profiles profiles) {
    this.profiles = profiles;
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
  public ResponseEntity<ProfileResponse> get(@AuthenticationPrincipal Jwt accessToken) {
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
  public ResponseEntity<ProfileResponse> update(
      @AuthenticationPrincipal Jwt accessToken,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ProfileChanges changes) {
    return respond(
        profiles.update(userId(accessToken), IfMatch.require(ifMatch), changes.getName()));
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
  private static ResponseEntity<ProfileResponse> respond(Profile profile) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(profile.version()).formattedTag())
        .body(ProfileResponse.from(profile));
  }

  /**
   * The properties a user may change on their own profile, as a JSON Merge Patch. A class rather
   * than a record: Jackson calls a setter only for a property the patch contains, so a left-out
   * name is kept while an explicit {@code null}, which would remove it, is refused.
   */
  public static final class ProfileChanges {

    @Size(max = 200) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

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
  }

  /**
   * The signed-in user's profile. It never carries the password hash, tokens, lockout state or
   * other internal fields.
   *
   * @param id the user id
   * @param email the sign-in email
   * @param emailVerified whether the user proved they own the email
   * @param name the name people read
   * @param roles the roles the user holds, in a fixed order
   */
  public record ProfileResponse(
      UUID id, String email, boolean emailVerified, String name, List<Role> roles) {

    /**
     * Copies a profile for the response.
     *
     * @param profile the profile
     * @return the response body
     */
    static ProfileResponse from(Profile profile) {
      // skipcq: JAVA-W1035 a record with five fields, not a class of static members
      return new ProfileResponse(
          profile.id(), profile.email(), profile.emailVerified(), profile.name(), profile.roles());
    }
  }
}
