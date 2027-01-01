package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.application.CheckMoves;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Dishes that go from one check to another, and checks that are put together (KAN-489). */
@RestController
@PreAuthorize("hasRole('STAFF')")
public class CheckMoveController {

  private final CheckMoves moves;
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param moves moves the dishes
   * @param queries reads both checks after that
   * @param managedLocations which locations each staff member works at
   */
  public CheckMoveController(
      CheckMoves moves, OrderQueries queries, ManagedLocations managedLocations) {
    this.moves = moves;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * Moves dishes to another check.
   *
   * @param orderId the check that gives them
   * @param ifMatch the version of it that the staff member read
   * @param request which dishes, and where to
   * @param accessToken the staff member
   * @return both checks
   */
  @PostMapping("/api/v1/orders/{orderId}/moved-lines")
  @Operation(
      operationId = "moveOrderLines",
      summary = "Move dishes to another unpaid check, or put two checks together",
      description =
          "Each dish keeps its price, its course and what the kitchen did with it. Without"
              + " toOrderId the dishes get a new check at the same table, without another"
              + " restaurant fee. Without lines everything goes: this check is then over, with"
              + " joinedInto naming the other one, and nobody is emailed.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "Both checks as they are now",
      content = @Content(schema = @Schema(implementation = MovedLinesResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "One of the two is paid, closed or wasn't taken by staff, they are not of one kind, or"
              + " the check that would end has a discount",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public MovedLinesResponse moveOrderLines(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody MovedLinesRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    UUID target = moves.move(orderId, request.toAsk(), IfMatch.require(ifMatch), staff);
    return new MovedLinesResponse(read(orderId, staff), read(target, staff));
  }

  private OrderResponse read(UUID orderId, StaffMember staff) {
    return OrderResponse.of(queries.detail(new OrderViewer.Staff(staff), orderId));
  }

  /**
   * What goes where.
   *
   * @param toOrderId the check that gets the dishes; a new one when left out
   * @param lines which dishes; everything when left out
   */
  @Schema(name = "MovedLinesRequest")
  record MovedLinesRequest(
      @Schema(description = "The check that gets the dishes. Left out, they get a new one")
          UUID toOrderId,
      @Schema(
              description =
                  "The dishes, and how many of each. Left out, everything goes to the other check")
          @Size(min = 1, max = 100) List<@NotNull @Valid MovedLine> lines) {

    /** Each line goes once. */
    @JsonIgnore
    @AssertTrue(
        message = "name each lineId once, with the number of its units that go to the other check")
    public boolean isEachLineOnce() {
      return lines == null
          || lines.stream().filter(Objects::nonNull).map(MovedLine::lineId).distinct().count()
              == lines.size();
    }

    /** Something has to stay, or go to a check that is there. */
    @JsonIgnore
    @AssertTrue(
        message = "name the dishes that go, or else the check that gets everything on this one")
    public boolean isSomethingAsked() {
      return lines != null || toOrderId != null;
    }

    CheckMoves.Ask toAsk() {
      return new CheckMoves.Ask(
          Optional.ofNullable(toOrderId),
          lines == null
              ? Map.of()
              : lines.stream().collect(Collectors.toMap(MovedLine::lineId, MovedLine::quantity)));
    }
  }

  /**
   * Some units of a line.
   *
   * @param lineId the line
   * @param quantity how many of it
   */
  @Schema(name = "MovedLine")
  record MovedLine(@NotNull UUID lineId, @NotNull @Min(1) @Max(50) Integer quantity) {}

  /**
   * Both checks.
   *
   * @param from the one that gave dishes
   * @param to the one that has them now
   */
  @Schema(name = "MovedLinesResponse")
  record MovedLinesResponse(OrderResponse from, OrderResponse to) {}
}
