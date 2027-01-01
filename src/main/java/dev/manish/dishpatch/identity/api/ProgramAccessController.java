package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.ProgramAccess;
import dev.manish.dishpatch.identity.application.ProgramAccess.Review;
import dev.manish.dishpatch.identity.application.ProgramAccess.Switch;
import dev.manish.dishpatch.identity.application.ProgramCalls;
import dev.manish.dishpatch.identity.application.ProgramCalls.Filter;
import dev.manish.dishpatch.identity.application.ProgramRequests;
import dev.manish.dishpatch.identity.domain.ProgramCall;
import dev.manish.dishpatch.identity.domain.ProgramConnection;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.mcp.ToolCallLog.Outcome;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Letting outside programs in and taking it back (KAN-372): the approval page's calls, the list of
 * connections and the restaurant's switch. The page gets the program's request as its own query,
 * asks the person to sign in to their restaurant, and passes that query on here unread.
 */
@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('MANAGER')")
public class ProgramAccessController {

  private final ProgramAccess access;
  private final ProgramCalls calls;
  private final AccessTokenProperties accessTokens;

  /**
   * Creates the controller.
   *
   * @param access the use cases
   * @param calls what programs asked for
   * @param accessTokens this API's public address
   */
  public ProgramAccessController(
      ProgramAccess access, ProgramCalls calls, AccessTokenProperties accessTokens) {
    this.access = access;
    this.calls = calls;
    this.accessTokens = accessTokens;
  }

  /**
   * What a program asks for.
   *
   * @param request the program's request
   * @return what to show before the person approves
   */
  @PostMapping("/program-requests/review")
  @Operation(
      summary = "Read what an outside program asks for, before approving it",
      description =
          "Show the name and the website together: the program chose its name itself, and only the"
              + " website is certain.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ProgramRequestReview.class)))
  @ProgramProblems
  public ProgramRequestReview reviewProgramRequest(@Valid @RequestBody ProgramRequest request) {
    return ProgramRequestReview.from(access.review(request.query()));
  }

  /**
   * Lets a program in.
   *
   * @param request the program's request
   * @param accessToken the owner's or manager's token
   * @return where to send the person
   */
  @PostMapping("/program-requests/approval")
  @Operation(
      summary = "Let an outside program act for the signed-in person",
      description =
          "Send the browser to the answer's address at once: it holds a code the program has five"
              + " minutes to use.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ProgramAnswer.class)))
  @ProgramProblems
  public ResponseEntity<ProgramAnswer> approveProgramRequest(
      @Valid @RequestBody ProgramRequest request, @AuthenticationPrincipal Jwt accessToken) {
    return answer(access.approve(request.query(), personOf(accessToken), versionOf(accessToken)));
  }

  /**
   * Turns a program away.
   *
   * @param request the program's request
   * @return where to send the person
   */
  @PostMapping("/program-requests/refusal")
  @Operation(
      summary = "Turn an outside program away",
      description = "Send the browser to the answer's address, so the program knows.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ProgramAnswer.class)))
  @ProgramProblems
  public ResponseEntity<ProgramAnswer> refuseProgramRequest(
      @Valid @RequestBody ProgramRequest request) {
    return answer(access.refuse(request.query()));
  }

  private static ResponseEntity<ProgramAnswer> answer(String address) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(new ProgramAnswer(address));
  }

  /**
   * Pages the connected programs.
   *
   * @param pageable the page number and size; any sort is ignored
   * @param accessToken the owner's or manager's token
   * @return one page of connections
   */
  @GetMapping("/program-connections")
  @Operation(
      summary = "Page the connected outside programs, last approved first",
      description = "An owner sees everyone's, a manager their own.")
  public PagedModel<ProgramConnectionResponse> listProgramConnections(
      @ParameterObject Pageable pageable, @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        access
            .connected(whoseConnections(accessToken), pageable)
            .map(ProgramConnectionResponse::from));
  }

  /**
   * Takes a program's access back.
   *
   * @param connectionId the connection
   * @param accessToken the owner's or manager's token
   * @return an empty 204
   */
  @DeleteMapping("/program-connections/{connectionId}")
  @Operation(
      summary = "Take an outside program's access back",
      description = "An owner may take back anyone's, a manager their own.")
  @ApiResponse(
      responseCode = "204",
      description = "It gets no new token, and the last one it holds stops working")
  @ApiResponse(
      responseCode = "404",
      description = "There is no such connection, or it is someone else's",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> disconnectProgram(
      @PathVariable UUID connectionId, @AuthenticationPrincipal Jwt accessToken) {
    access.disconnect(connectionId, whoseConnections(accessToken));
    return ResponseEntity.noContent().build();
  }

  /**
   * What programs asked for, newest first.
   *
   * @param connectionId only this connection's
   * @param from only calls at or after this time
   * @param to only calls before this time
   * @param pageable the page number and size; any sort is ignored
   * @param accessToken the caller's token
   * @return one page of calls
   */
  @GetMapping("/program-calls")
  @Operation(
      summary = "Page what connected outside programs asked for, newest first",
      description =
          "An owner sees everyone's, a manager their own. Kept for 90 days, also after a program"
              + " was disconnected. Says what was asked and never what was answered.")
  public PagedModel<ProgramCallResponse> listProgramCalls(
      @Parameter(description = "Only this connection's") @RequestParam(required = false)
          UUID connectionId,
      @Parameter(description = "Only calls at or after this time") @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only calls before this time") @RequestParam(required = false)
          Instant to,
      @ParameterObject Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        calls
            .search(new Filter(whoseConnections(accessToken), connectionId, from, to), pageable)
            .map(ProgramCallResponse::from));
  }

  /**
   * The restaurant's switch.
   *
   * @return whether programs can be connected
   */
  @GetMapping("/program-access-settings")
  @Operation(summary = "Read whether outside programs can be connected")
  public ProgramAccessSettings getProgramAccessSettings() {
    return ProgramAccessSettings.from(access.current(), accessTokens.issuer());
  }

  /**
   * Turns the restaurant's switch on or off.
   *
   * @param change on or off
   * @return the switch after the change
   */
  @PutMapping("/program-access-settings")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      summary = "Let the restaurant's owners and managers connect outside programs, or stop it",
      description = "Turning it off ends every connection.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ProgramAccessSettings.class)))
  @ApiResponse(
      responseCode = "503",
      description = "PROGRAM_ACCESS_NOT_AVAILABLE: this installation has no approval page",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ProgramAccessSettings changeProgramAccessSettings(
      @Valid @RequestBody ProgramAccessChange change) {
    access.allow(change.allowed());
    return ProgramAccessSettings.from(access.current(), accessTokens.issuer());
  }

  /** No account has the version of a token that names none. */
  private static long versionOf(Jwt accessToken) {
    return accessToken.getClaims().get(AccessTokenIssuer.TOKEN_VERSION_CLAIM)
            instanceof Number version
        ? version.longValue()
        : -1;
  }

  private static UUID personOf(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /** Nobody in particular for an owner, who looks after everyone's; otherwise the caller. */
  private static UUID whoseConnections(Jwt accessToken) {
    return accessToken
            .getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM)
            .contains(Role.OWNER.name())
        ? null
        : personOf(accessToken);
  }

  /**
   * A program's request.
   *
   * @param query the approval page's own query, exactly as it came
   */
  public record ProgramRequest(
      @NotBlank @Size(max = 4000) @Schema(
              description = "The approval page's own query (location.search), exactly as it came",
              example = "?response_type=code&client_id=abc&redirect_uri=https%3A%2F%2Fexample.com")
          String query) {}

  /**
   * What a program asks for.
   *
   * @param programName what the program calls itself
   * @param returnsTo the website the person goes back to
   * @param permissions what it would be able to do, in plain words
   */
  public record ProgramRequestReview(
      @Schema(description = "What the program calls itself, which nobody checked")
          String programName,
      @Schema(
              description =
                  "The website the person goes back to; localhost, 127.0.0.1 or [::1] is their own"
                      + " computer",
              example = "example.com")
          String returnsTo,
      List<ProgramPermission> permissions) {

    static ProgramRequestReview from(Review review) {
      return new ProgramRequestReview(
          review.program().getName(),
          review.returnsTo(),
          review.scopes().stream().map(ProgramPermission::from).toList());
    }
  }

  /**
   * One thing a program may do.
   *
   * @param scope its name in the protocol
   * @param description what it means
   */
  public record ProgramPermission(
      @Schema(example = "restaurant:read") String scope, String description) {

    static ProgramPermission from(ProgramScope scope) {
      return new ProgramPermission(scope.value(), scope.description());
    }
  }

  /**
   * Where the person goes next.
   *
   * @param redirectTo the program's address with the answer
   */
  public record ProgramAnswer(String redirectTo) {}

  /**
   * A connected program.
   *
   * @param id the connection
   * @param programName what the program calls itself
   * @param userId who let it in
   * @param userName their name
   * @param permissions what it may do
   * @param approvedAt when they last approved it
   * @param lastUsedAt when it last got a token, absent when it never did
   */
  public record ProgramConnectionResponse(
      UUID id,
      String programName,
      UUID userId,
      String userName,
      List<ProgramPermission> permissions,
      Instant approvedAt,
      @Schema(description = "A program in use gets a token every few minutes") Instant lastUsedAt) {

    static ProgramConnectionResponse from(ProgramConnection connection) {
      return new ProgramConnectionResponse(
          connection.getId(),
          connection.getProgram().getName(),
          connection.getPerson().getId(),
          connection.getPerson().getName(),
          connection.getScopes().stream().map(ProgramPermission::from).toList(),
          connection.getApprovedAt(),
          connection.getLastUsedAt().orElse(null));
    }
  }

  /**
   * Something a program asked for.
   *
   * @param askedAt when
   * @param connectionId the connection it used, which may be gone
   * @param programName what it called itself, which nobody checked
   * @param userId whom it asked for
   * @param userName their name
   * @param tool what it used
   * @param title what that is called for people
   * @param location the one location it asked about
   * @param from the first day it asked for
   * @param to the last day it asked for
   * @param outcome how it ended
   */
  public record ProgramCallResponse(
      Instant askedAt,
      UUID connectionId,
      String programName,
      UUID userId,
      String userName,
      @Schema(example = "heyord_list_refunds") String tool,
      @Schema(description = "What the tool is called for people", example = "Refunds") String title,
      @Schema(
              description =
                  "The one location it asked about; absent for every location the person may see,"
                      + " and when it got no answer")
          String location,
      @Schema(description = "The first day it asked for, absent when it named none") LocalDate from,
      @Schema(description = "The last day it asked for, absent when it named none") LocalDate to,
      @Schema(
              description =
                  "ANSWERED, REFUSED when the person may not see it or it isn't there, or FAILED"
                      + " when something went wrong")
          Outcome outcome) {

    static ProgramCallResponse from(ProgramCall call) {
      return new ProgramCallResponse(
          call.getCreatedAt(),
          call.getConnectionId(),
          call.getProgramName(),
          call.getPerson().getId(),
          call.getPerson().getName(),
          call.getTool(),
          call.getTitle(),
          call.getLocationName().orElse(null),
          call.getPeriodStart().orElse(null),
          call.getPeriodEnd().orElse(null),
          call.getOutcome());
    }
  }

  /**
   * Whether programs can be connected.
   *
   * @param available whether this installation can at all
   * @param allowed whether an owner turned it on
   * @param address what a person types into their chat app to connect it; absent when unavailable
   */
  public record ProgramAccessSettings(
      @Schema(description = "false hides the feature: this installation has no approval page")
          boolean available,
      boolean allowed,
      @Schema(
              description =
                  "What a person types into their chat app to connect it; absent when unavailable",
              example = "https://api.example.com/mcp")
          String address) {

    static ProgramAccessSettings from(Switch current, String issuer) {
      return new ProgramAccessSettings(
          current.available(),
          current.allowed(),
          current.available() ? issuer + ProgramRequests.RESOURCE_PATH : null);
    }
  }

  /**
   * A change of the switch.
   *
   * @param allowed whether owners and managers may connect programs
   */
  public record ProgramAccessChange(@NotNull Boolean allowed) {}
}
