package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.application.DrawerCloseOuts;
import dev.manish.dishpatch.payment.application.DrawerSessions;
import dev.manish.dishpatch.payment.application.DrawerSessions.MovementAsk;
import dev.manish.dishpatch.payment.domain.DrawerMovement;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cash drawer of a paired till (KAN-375, KAN-377). Whoever moves cash entered their PIN on the
 * till, so those requests never name it. Managers and owners also read sessions and close them away
 * from it.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/drawer-sessions")
public class DrawerSessionController {

  private static final String AT_TILL = "hasRole('STAFF') and principal.hasClaim('device')";

  private static final SortAllowlist SORTS = SortAllowlist.of("openedAt");

  private final DrawerSessions drawers;
  private final DrawerCloseOuts closeOuts;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param drawers opens, uses and closes drawers
   * @param closeOuts reads what their sessions came to
   * @param managedLocations which locations each staff member works at
   */
  public DrawerSessionController(
      DrawerSessions drawers, DrawerCloseOuts closeOuts, ManagedLocations managedLocations) {
    this.drawers = drawers;
    this.closeOuts = closeOuts;
    this.managedLocations = managedLocations;
  }

  /**
   * Opens the till's drawer with the cash put in it.
   *
   * @param locationId the till's location
   * @param body the cash put in it
   * @param accessToken the staff member at the till
   * @return the open session
   */
  @PostMapping
  @PreAuthorize(AT_TILL)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "openDrawerSession",
      summary = "Open the till's cash drawer with the cash put in it",
      description = "Cash is taken and given back only while the drawer is open.")
  @ApiResponse(
      responseCode = "201",
      description = "Open",
      content = @Content(schema = @Schema(implementation = DrawerSessionResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is already open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerSessionResponse openDrawerSession(
      @PathVariable UUID locationId,
      @Valid @RequestBody OpenDrawerRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return DrawerSessionResponse.of(
        drawers.open(locationId, body.openingFloat(), staff(accessToken)));
  }

  /**
   * The till's open drawer session.
   *
   * @param locationId the till's location
   * @param accessToken the staff member at the till
   * @return the session
   */
  @GetMapping("/current")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "getCurrentDrawerSession",
      summary = "Read the till's open drawer session")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = DrawerSessionResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is not open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerSessionResponse getCurrentDrawerSession(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return DrawerSessionResponse.of(drawers.current(locationId, staff(accessToken)));
  }

  /**
   * Puts cash in the till's open drawer, takes it out, or opens it for no sale.
   *
   * @param locationId the till's location
   * @param idempotencyKey the client's key for this request
   * @param body what to do and why
   * @param accessToken the staff member at the till
   * @return the movement
   */
  @PostMapping("/current/movements")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "moveDrawerCash",
      summary = "Put cash in the till's drawer, take it out, or open it for no sale",
      description =
          "Anyone at the till may put cash in. Taking it out and opening the drawer for no sale"
              + " need a manager or an owner, at the till or with a CASH_DRAWER approval.")
  @ApiResponse(
      responseCode = "201",
      description = "Recorded",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = DrawerMovementResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "It needs a manager's approval",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is not open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The drawer doesn't hold that much cash, or the approval can't be used",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<DrawerMovementResponse> moveDrawerCash(
      @PathVariable UUID locationId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody MoveCashRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<DrawerReport.Movement> response =
        drawers.move(locationId, body.ask(), staff(accessToken), idempotencyKey);
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder.body(DrawerMovementResponse.of(response.body()));
  }

  /**
   * Closes a drawer with the cash counted in it.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param body the cash counted, and a manager's approval
   * @param accessToken who counted it
   * @return what the session came to
   */
  @PostMapping("/{sessionId}/close")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "closeDrawerSession",
      summary = "Close a till's drawer with the cash counted in it",
      description =
          "Staff close the drawer of the till they are at, with a manager's CLOSE_DRAWER approval."
              + " Managers and owners need none, and may close any drawer of their location.")
  @ApiResponse(
      responseCode = "200",
      description = "Closed; what the session came to",
      content = @Content(schema = @Schema(implementation = DrawerReportResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "It needs a manager's approval",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location, or the till, has no such session",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The drawer is closed already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerReportResponse closeDrawerSession(
      @PathVariable UUID locationId,
      @PathVariable UUID sessionId,
      @Valid @RequestBody CloseDrawerRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return DrawerReportResponse.of(
        drawers.close(
            locationId, sessionId, body.counted(), body.approvalId(), staff(accessToken)));
  }

  /**
   * The till's last drawer session, once it is closed.
   *
   * @param locationId the till's location
   * @param accessToken the staff member at the till
   * @return the session, or nothing while the drawer is open or when it was never opened
   */
  @GetMapping("/last-closed")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "getLastClosedDrawerSession",
      summary = "Name the till's last closed drawer session, which can be opened again",
      description =
          "It has no amounts, which are for managers and whoever closed it. Empty while the"
              + " drawer is open.")
  @ApiResponse(responseCode = "200", description = "OK")
  public LastClosedDrawerResponse getLastClosedDrawerSession(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return new LastClosedDrawerResponse(
        drawers.lastClosed(locationId, staff(accessToken)).map(ClosedDrawer::of).orElse(null));
  }

  /**
   * Opens a closed drawer again after a mistake.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param body why, and a manager's approval
   * @param accessToken who opens it
   * @return the open session
   */
  @PostMapping("/{sessionId}/reopen")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "reopenDrawerSession",
      summary = "Open a till's last closed drawer again",
      description =
          "The session goes on as if it was never closed, and is counted again at the end; the"
              + " count it was closed with stays in the report's earlierCounts. Staff need a"
              + " manager's REOPEN_DRAWER approval, managers and owners none.")
  @ApiResponse(
      responseCode = "200",
      description = "Open again",
      content = @Content(schema = @Schema(implementation = DrawerSessionResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "It needs a manager's approval",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location, or the till, has no such session",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "DRAWER_NOT_LAST: a newer drawer was opened on the till and closed since",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerSessionResponse reopenDrawerSession(
      @PathVariable UUID locationId,
      @PathVariable UUID sessionId,
      @Valid @RequestBody ReopenDrawerRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return DrawerSessionResponse.of(
        drawers.reopen(
            locationId,
            sessionId,
            new DrawerSessions.ReopenAsk(body.reason(), body.approvalId()),
            staff(accessToken)));
  }

  /**
   * Pages a location's drawer sessions, newest first.
   *
   * @param locationId the location
   * @param pageable the page number and size
   * @param accessToken a manager or an owner
   * @return one page
   */
  @GetMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "listDrawerSessions", summary = "Page a location's drawer sessions")
  // Listing any response replaces the 200 springdoc infers; with no content it is read from the
  // return type.
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<DrawerSessionResponse> listDrawerSessions(
      @PathVariable UUID locationId,
      @ParameterObject @PageableDefault(sort = "openedAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        closeOuts
            .at(locationId, SORTS.apply(pageable), staff(accessToken))
            .map(DrawerSessionResponse::of));
  }

  /**
   * What a drawer session came to, or comes to so far.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param accessToken a manager, an owner, or whoever closed it
   * @return the report
   */
  @GetMapping("/{sessionId}")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getDrawerSession",
      summary = "Read what a drawer session came to",
      description =
          "For managers and owners, and for whoever closed it. Until it is closed, the figures are"
              + " what it comes to so far.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = DrawerReportResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such session",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerReportResponse getDrawerSession(
      @PathVariable UUID locationId,
      @PathVariable UUID sessionId,
      @AuthenticationPrincipal Jwt accessToken) {
    return DrawerReportResponse.of(closeOuts.read(locationId, sessionId, staff(accessToken)));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Opens a drawer.
   *
   * @param openingFloat the cash put in it
   */
  public record OpenDrawerRequest(
      @Schema(type = "string", description = "The cash put in the drawer")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal openingFloat) {}

  /**
   * Moves cash without a sale.
   *
   * @param kind in, out or neither
   * @param amount how much; left out for {@code NO_SALE}
   * @param reason why
   * @param approvalId a manager's {@code CASH_DRAWER} approval; staff need it for all but {@code
   *     PAY_IN}
   */
  @Schema(name = "MoveDrawerCashRequest")
  public record MoveCashRequest(
      @NotNull DrawerMovementKind kind,
      @Schema(type = "string", description = "How much; leave it out for NO_SALE")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @NotBlank @Size(max = DrawerMovement.MAX_REASON) String reason,
      @Schema(description = "A manager's CASH_DRAWER approval; staff need it for all but PAY_IN")
          UUID approvalId) {

    MovementAsk ask() {
      if ((amount == null) != (kind == DrawerMovementKind.NO_SALE)) {
        throw new DomainException(
            PlatformErrorCode.VALIDATION_FAILED,
            "Give an amount for PAY_IN and PAY_OUT, and none for NO_SALE.");
      }
      return new MovementAsk(kind, amount == null ? BigDecimal.ZERO : amount, reason, approvalId);
    }
  }

  /**
   * Closes a drawer.
   *
   * @param counted the cash in it
   * @param approvalId a manager's {@code CLOSE_DRAWER} approval, which staff need
   */
  public record CloseDrawerRequest(
      @Schema(type = "string", description = "The cash counted in the drawer")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal counted,
      @Schema(description = "A manager's CLOSE_DRAWER approval, which staff need")
          UUID approvalId) {}

  /**
   * Opens a closed drawer again.
   *
   * @param reason why
   * @param approvalId a manager's {@code REOPEN_DRAWER} approval, which staff need
   */
  public record ReopenDrawerRequest(
      @Schema(description = "Why", example = "Counted the wrong drawer")
          @NotBlank @Size(max = DrawerMovement.MAX_REASON) String reason,
      @Schema(description = "A manager's REOPEN_DRAWER approval, which staff need")
          UUID approvalId) {}

  /**
   * The till's last drawer, when it is closed.
   *
   * @param session the session; absent while the drawer is open or when it was never opened
   */
  public record LastClosedDrawerResponse(
      @Schema(description = "Absent while the drawer is open, and when it was never opened")
          ClosedDrawer session) {}

  /**
   * A closed drawer session, without what it came to.
   *
   * @param id the session
   * @param openedAt when it was opened
   * @param closedAt when it was closed
   * @param closedBy who counted it
   */
  public record ClosedDrawer(UUID id, Instant openedAt, Instant closedAt, UUID closedBy) {

    static ClosedDrawer of(DrawerSession session) {
      return new ClosedDrawer(
          session.getId(),
          session.getOpenedAt(),
          session.getClosedAt().orElseThrow(),
          session.getClosedBy().orElseThrow());
    }
  }

  /**
   * A till's drawer session.
   *
   * @param id the session
   * @param locationId the till's location
   * @param deviceId the paired till
   * @param openingFloat the cash put in it
   * @param currency the ISO 4217 code of the amounts
   * @param openedBy the staff member who opened it
   * @param openedAt when
   * @param closedAt when it was closed; absent, like the rest, while it is open
   * @param closedBy who counted the cash
   * @param expected the cash that should have been in it
   * @param counted the cash in it
   */
  public record DrawerSessionResponse(
      UUID id,
      UUID locationId,
      UUID deviceId,
      BigDecimal openingFloat,
      String currency,
      UUID openedBy,
      Instant openedAt,
      Instant closedAt,
      UUID closedBy,
      BigDecimal expected,
      BigDecimal counted) {

    static DrawerSessionResponse of(DrawerSession session) {
      return new DrawerSessionResponse(
          session.getId(),
          session.getLocationId(),
          session.getDeviceId(),
          session.getOpeningFloat().amount(),
          session.getOpeningFloat().currency().getCurrencyCode(),
          session.getOpenedBy(),
          session.getOpenedAt(),
          session.getClosedAt().orElse(null),
          session.getClosedBy().orElse(null),
          session.getExpected().map(Money::amount).orElse(null),
          session.getCounted().map(Money::amount).orElse(null));
    }
  }
}
