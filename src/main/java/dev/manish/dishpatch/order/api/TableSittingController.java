package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.application.TableSittings;
import dev.manish.dishpatch.order.domain.TableSitting;
import dev.manish.dishpatch.order.domain.TableSitting.Party;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Guests who sit at a table before they order, and tables that stand together (KAN-485). */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/table-sittings")
@PreAuthorize("hasRole('STAFF')")
public class TableSittingController {

  private final TableSittings sittings;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param sittings seats guests and frees tables
   * @param managedLocations which locations each staff member works at
   */
  public TableSittingController(TableSittings sittings, ManagedLocations managedLocations) {
    this.sittings = sittings;
    this.managedLocations = managedLocations;
  }

  /**
   * The tables that are taken without an order of their own.
   *
   * @param locationId the location
   * @param accessToken the staff member
   * @return them, the longest taken first
   */
  @GetMapping
  @Operation(
      operationId = "listTableSittings",
      summary = "List the tables whose guests did not order yet, and those that stand together",
      description =
          "A table with an order is not here: the order says who sits there. A table that stands"
              + " with another one is, with joinedTo.")
  public List<TableSittingResponse> listTableSittings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return sittings.at(locationId, staff(accessToken)).stream()
        .map(TableSittingResponse::of)
        .toList();
  }

  /**
   * Seats guests at a table, or puts the table beside another one.
   *
   * @param locationId the location
   * @param tableId the table
   * @param request who sits there, or the other table
   * @param accessToken the staff member
   * @return the table
   */
  @PutMapping("/{tableId}")
  @Operation(
      operationId = "seatGuests",
      summary = "Seat guests who did not order yet, or put a table beside another one",
      description =
          "Their first order at the table takes over since when they are there and who serves them."
              + " With joinedTo the guests of that table sit at both, until its last order is over."
              + " Orders stay where they are: move or join them first.")
  @ApiResponse(responseCode = "200", description = "OK")
  public TableSittingResponse seatGuests(
      @PathVariable UUID locationId,
      @PathVariable UUID tableId,
      @Valid @RequestBody TableSittingRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = staff(accessToken);
    return TableSittingResponse.of(
        request.joinedTo() == null
            ? sittings.seat(locationId, tableId, request.toParty(), staff)
            : sittings.join(locationId, tableId, request.joinedTo(), staff));
  }

  /**
   * Frees a table.
   *
   * @param locationId the location
   * @param tableId the table
   * @param accessToken the staff member
   */
  @DeleteMapping("/{tableId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "freeTable",
      summary = "Free a table whose guests left without ordering, or stand it alone again",
      description = "Safe to repeat. An order at the table stays.")
  @ApiResponse(responseCode = "204", description = "The table is free")
  public void freeTable(
      @PathVariable UUID locationId,
      @PathVariable UUID tableId,
      @AuthenticationPrincipal Jwt accessToken) {
    sittings.free(locationId, tableId, staff(accessToken));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Who sits at a table.
   *
   * @param guests how many they are; unknown when left out
   * @param name whose table it is, such as the name of a party; optional
   * @param serverId who serves them; optional
   * @param joinedTo the table it stands with from now on, without any of the others
   */
  @Schema(name = "TableSittingRequest")
  record TableSittingRequest(
      @Schema(description = "How many guests there are. Left out, nobody counted them")
          @Min(1) @Max(Seating.GUESTS_MAX) Integer guests,
      @Schema(description = "A name for them, if any") @Size(max = Party.LABEL_MAX) String name,
      @Schema(description = "Who serves them: someone with a PIN at this location") UUID serverId,
      @Schema(
              description =
                  "The table it stands with from now on, for one large group. Then leave the"
                      + " others out")
          UUID joinedTo) {

    /** The guests of a joined table are the other one's. */
    @JsonIgnore
    @AssertTrue(
        message = "leave guests, name and serverId out with joinedTo: the other table says them")
    public boolean isOneThing() {
      return joinedTo == null || (guests == null && name == null && serverId == null);
    }

    Party toParty() {
      return new Party(
          Optional.ofNullable(guests), Optional.ofNullable(name), Optional.ofNullable(serverId));
    }
  }

  /**
   * A table that is taken.
   *
   * @param tableId the table
   * @param joinedTo the table it stands with; absent for one that stands alone
   * @param guests how many guests there are; absent when nobody said
   * @param name their name; absent for none
   * @param serverId who serves them; absent when nobody said
   * @param seatedAt since when they are there
   */
  public record TableSittingResponse(
      UUID tableId, UUID joinedTo, Integer guests, String name, UUID serverId, Instant seatedAt) {

    static TableSittingResponse of(TableSitting sitting) {
      Party party = sitting.getParty();
      return new TableSittingResponse(
          sitting.getTableId(),
          sitting.getJoinedTableId().orElse(null),
          party.guests().orElse(null),
          party.label().orElse(null),
          party.serverId().orElse(null),
          sitting.getSeatedAt());
    }

    /** Leaves the name out of logs. */
    @Override
    public String toString() {
      return "TableSittingResponse[tableId=%s]".formatted(tableId);
    }
  }
}
