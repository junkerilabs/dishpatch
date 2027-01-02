package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.KitchenTickets;
import dev.manish.dishpatch.order.application.KitchenTickets.StationPart;
import dev.manish.dishpatch.order.application.KitchenTickets.Ticket;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a location's kitchen screens show and do (KAN-370): the tickets of a station or of expo,
 * lines done, put first (KAN-451) or somewhere else (KAN-454), start (KAN-383), bump and recall.
 * Each change goes out on the location's live order stream, a start as {@code STATUS} and the
 * others as {@code KITCHEN}, so the other screens read the ticket again.
 */
@RestController
@PreAuthorize("hasAnyRole('STAFF', 'DEVICE_KITCHEN')")
public class KitchenTicketController {

  private static final String TICKETS = "/api/v1/locations/{locationId}/kitchen-tickets";
  private static final String TICKET = TICKETS + "/{orderId}";

  private final KitchenTickets tickets;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param tickets reads and changes the tickets
   * @param managedLocations reads the locations each person works at
   */
  public KitchenTicketController(KitchenTickets tickets, ManagedLocations managedLocations) {
    this.tickets = tickets;
    this.managedLocations = managedLocations;
  }

  /**
   * The tickets a screen works on.
   *
   * @param locationId the location
   * @param stationId the screen's station
   * @param later whether to include orders whose kitchen time has not come
   * @param accessToken the caller's access token
   * @return the tickets, those a cook put first and then the one to start first at the top
   */
  @GetMapping(TICKETS)
  @Operation(
      operationId = "listKitchenTickets",
      summary = "List the open tickets of a kitchen station, or of expo",
      description =
          "The accepted orders of the last 24 hours that this screen has not bumped, at most 200."
              + " Two hours after the location closes, those from before are gone."
              + " An order that is cancelled after the kitchen may have started it stays, with its"
              + " status, until it is bumped. An order for later shows from its kitchenAt, or"
              + " at a station from the station's own when that is sooner. Those with priority come"
              + " first.")
  @ApiResponse(responseCode = "200", description = "OK")
  public List<KitchenTicketResponse> openTickets(
      @PathVariable UUID locationId,
      @Parameter(description = "Only orders with a dish of this station; leave out for expo")
          @RequestParam(required = false)
          UUID stationId,
      @Parameter(description = "Also list the orders whose kitchen time has not come")
          @RequestParam(defaultValue = "false")
          boolean later,
      @AuthenticationPrincipal Jwt accessToken) {
    return tickets
        .open(staff(accessToken), locationId, Optional.ofNullable(stationId), later)
        .stream()
        .map(KitchenTicketResponse::of)
        .toList();
  }

  /**
   * The tickets a screen bumped lately.
   *
   * @param locationId the location
   * @param stationId the screen's station
   * @param accessToken the caller's access token
   * @return the tickets, the latest bump first
   */
  @GetMapping(TICKETS + "/bumped")
  @Operation(
      operationId = "listBumpedKitchenTickets",
      summary = "List what a kitchen station, or expo, bumped lately, to recall a ticket",
      description =
          "The last 24 hours, at most 50. A station's list also has the orders that expo bumped and"
              + " the station makes part of.")
  @ApiResponse(responseCode = "200", description = "OK")
  public List<KitchenTicketResponse> bumpedTickets(
      @PathVariable UUID locationId,
      @Parameter(description = "The station; leave out for expo") @RequestParam(required = false)
          UUID stationId,
      @AuthenticationPrincipal Jwt accessToken) {
    return tickets.bumped(staff(accessToken), locationId, Optional.ofNullable(stationId)).stream()
        .map(KitchenTicketResponse::of)
        .toList();
  }

  /**
   * Marks a line done, or not done.
   *
   * @param locationId the location
   * @param orderId the order
   * @param lineId the line
   * @param request whether it is done
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PutMapping(TICKET + "/lines/{lineId}/done")
  @Operation(operationId = "markKitchenLine", summary = "Mark a line of a ticket done, or not done")
  @TicketResponses
  public KitchenTicketResponse markLine(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @PathVariable UUID lineId,
      @Valid @RequestBody LineDoneRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.mark(staff(accessToken), locationId, orderId, lineId, request.done()));
  }

  /**
   * Puts a ticket first, or back in its place.
   *
   * @param locationId the location
   * @param orderId the order
   * @param request whether it comes first
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PutMapping(TICKET + "/priority")
  @Operation(
      operationId = "prioritizeKitchenTicket",
      summary = "Put a ticket above the others on every screen, or back in its place")
  @TicketResponses
  public KitchenTicketResponse prioritizeTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Valid @RequestBody TicketPriorityRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.prioritize(staff(accessToken), locationId, orderId, request.priority()));
  }

  /**
   * Puts a ticket somewhere else on the board.
   *
   * @param locationId the location
   * @param orderId the order
   * @param request which ticket it stands behind from now on
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PutMapping(TICKET + "/place")
  @Operation(
      operationId = "moveKitchenTicket",
      summary = "Put a ticket right behind another one on every screen, or at the front",
      description =
          "Tickets with priority stay above the others, so a ticket moves among its own. New"
              + " tickets still come in at the end. 409 also when the ticket to stand behind has"
              + " left the board.")
  @TicketResponses
  public KitchenTicketResponse moveTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Valid @RequestBody TicketPlaceRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.move(
            staff(accessToken), locationId, orderId, Optional.ofNullable(request.afterOrderId())));
  }

  /**
   * Starts a ticket.
   *
   * @param locationId the location
   * @param orderId the order
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PostMapping(TICKET + "/start")
  @Operation(
      operationId = "startKitchenTicket",
      summary = "Start a ticket: its order is being prepared",
      description =
          "Moves a confirmed order to PREPARING, which its customer sees. An order for later starts"
              + " now, from 4 hours before its kitchenAt; until then the answer is 409. Starting an"
              + " order that is already past that changes nothing.")
  @TicketResponses
  public KitchenTicketResponse startTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.start(staff(accessToken), locationId, orderId, person(accessToken)));
  }

  /**
   * Finishes a ticket at a station, or at expo.
   *
   * @param locationId the location
   * @param orderId the order
   * @param stationId the station
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PostMapping(TICKET + "/bump")
  @Operation(
      operationId = "bumpKitchenTicket",
      summary = "Finish a ticket at a kitchen station, or at expo",
      description =
          "A station's bump takes the ticket off that station's screen. Expo's takes it off every"
              + " screen and makes the order ready, unless the kitchen's setup leaves that to"
              + " staff; for an order for later it does so"
              + " from 4 hours before its kitchenAt, and until then the answer is 409."
              + " Bumping twice changes nothing.")
  @TicketResponses
  @StationNotOnOrder
  public KitchenTicketResponse bumpTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Parameter(description = "The station; leave out for expo") @RequestParam(required = false)
          UUID stationId,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.bump(
            staff(accessToken),
            locationId,
            orderId,
            Optional.ofNullable(stationId),
            person(accessToken)));
  }

  /**
   * Puts a ticket back on a station's screen, or on every screen.
   *
   * @param locationId the location
   * @param orderId the order
   * @param stationId the station
   * @param accessToken the caller's access token
   * @return the ticket
   */
  @PostMapping(TICKET + "/recall")
  @Operation(
      operationId = "recallKitchenTicket",
      summary = "Put a ticket back on a kitchen station's screen, or on every screen",
      description =
          "The lines that were marked done stay marked. An order that was ready is being made"
              + " again; one that was sent out or handed over stays so.")
  @TicketResponses
  @StationNotOnOrder
  public KitchenTicketResponse recallTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Parameter(description = "The station; leave out for every screen")
          @RequestParam(required = false)
          UUID stationId,
      @AuthenticationPrincipal Jwt accessToken) {
    return KitchenTicketResponse.of(
        tickets.recall(
            staff(accessToken),
            locationId,
            orderId,
            Optional.ofNullable(stationId),
            person(accessToken)));
  }

  /** Who the order's history names: nobody when a paired screen asks. */
  private static Optional<UUID> person(Jwt accessToken) {
    return TokenAudience.DEVICE.isFor(accessToken)
        ? Optional.empty()
        : Optional.of(UUID.fromString(accessToken.getSubject()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Whether a line is done.
   *
   * @param done true for done
   */
  public record LineDoneRequest(@NotNull Boolean done) {}

  /**
   * Whether a ticket comes first.
   *
   * @param priority true for first
   */
  public record TicketPriorityRequest(@NotNull Boolean priority) {}

  /**
   * Where a ticket goes.
   *
   * @param afterOrderId the order that it stands right behind, or nothing for the front
   */
  public record TicketPlaceRequest(
      @Schema(description = "The order it stands right behind; leave out for the front")
          UUID afterOrderId) {}

  /**
   * An order as the kitchen works on it.
   *
   * @param orderId the order
   * @param orderNumber the number staff and the customer see
   * @param status where the order stands
   * @param fulfillment pickup, delivery or for here
   * @param channel where it was placed: the website, a till, an app or a place outside
   * @param externalNumber its number where it was made; absent for an order made here (KAN-453)
   * @param otherTillNumber its number in another till it was copied to; absent for none (KAN-453)
   * @param label what staff call the order by, such as a table; absent for none
   * @param customerName the name of whoever ordered; absent when unknown
   * @param placedAt when it was placed
   * @param requestedTime the later time the customer asked for; absent for as soon as possible
   * @param kitchenAt when the kitchen starts an order for later; absent for as soon as possible
   * @param specialInstructions the customer's note for the order; empty for none
   * @param lines what was ordered
   * @param stations the stations that make part of it
   * @param allStationsDone whether every one of them bumped it
   * @param bumpedAt when expo bumped it; absent while it is on the board
   * @param cancelledAt when it was cancelled; absent when it was not
   * @param changedAt when staff last changed the order; absent when they did not
   * @param removedLines what that change took off; absent for nothing
   * @param priority whether a cook put it above the others
   * @param place where it stands among those with the same priority, lowest first
   * @param waitingLines what staff send later, course by course; absent for nothing
   * @param table where the guests sit; absent without a table
   * @param guests how many they are; absent when nobody said
   */
  public record KitchenTicketResponse(
      UUID orderId,
      String orderNumber,
      OrderStatus status,
      Fulfillment fulfillment,
      OrderChannel channel,
      @Schema(description = "Its number where it was made; absent for an order made here")
          String externalNumber,
      @Schema(description = "Its number in another till that it was copied to; absent for none")
          String otherTillNumber,
      String label,
      String customerName,
      Instant placedAt,
      Instant requestedTime,
      Instant kitchenAt,
      String specialInstructions,
      List<KitchenLine> lines,
      List<KitchenStationPart> stations,
      boolean allStationsDone,
      Instant bumpedAt,
      Instant cancelledAt,
      @Schema(description = "When staff last changed the order; absent when they did not")
          Instant changedAt,
      @Schema(description = "What that change took off; absent for nothing")
          List<KitchenLine> removedLines,
      @Schema(description = "Whether a cook put it above the others") boolean priority,
      @Schema(
              description =
                  "Where it stands among those with the same priority, lowest first: the time the"
                      + " kitchen starts it, in milliseconds since 1970, unless a cook moved it")
          double place,
      @Schema(
              description =
                  "What is on the order and not yet to be made: staff send it later, course by"
                      + " course. Absent for nothing")
          List<KitchenLine> waitingLines,
      @Schema(description = "Where the guests sit; absent without a table")
          OrderResponse.OrderTable table,
      @Schema(description = "How many guests there are; absent when nobody said") Integer guests) {

    static KitchenTicketResponse of(Ticket ticket) {
      Summary order = ticket.order();
      return new KitchenTicketResponse(
          order.id(),
          order.orderNumber(),
          order.status(),
          order.fulfillment(),
          order.channel(),
          order.externalNumber().orElse(null),
          ticket.otherTillNumber().orElse(null),
          order.label().orElse(null),
          order.customerName().orElse(null),
          order.placedAt(),
          order.requestedTime().orElse(null),
          order.kitchenAt().orElse(null),
          order.specialInstructions(),
          ticket.lines().stream().map(KitchenLine::of).toList(),
          ticket.stations().stream().map(KitchenStationPart::of).toList(),
          ticket.isDoneAtEveryStation(),
          ticket.closedAt().orElse(null),
          ticket.cancelledAt().orElse(null),
          order.lastChange().map(OrderView.LastChange::at).orElse(null),
          order
              .lastChange()
              .map(OrderView.LastChange::removed)
              .filter(removed -> !removed.isEmpty())
              .map(removed ->
                  removed.stream()
                      .map(line -> KitchenLine.of(line, false, KitchenMark.NONE, 0))
                      .toList())
              .orElse(null),
          ticket.priority(),
          ticket.place(),
          ticket.waiting().isEmpty()
              ? null
              : ticket.waiting().stream()
                  .map(line -> KitchenLine.of(line, false, KitchenMark.NONE, 0))
                  .toList(),
          order.seating().table().map(OrderResponse.OrderTable::of).orElse(null),
          order.seating().guests().orElse(null));
    }

    /** Leaves the customer's name and notes out of logs. */
    @Override
    public String toString() {
      return "KitchenTicketResponse[orderId=%s, status=%s]".formatted(orderId, status);
    }
  }

  /**
   * One line of a ticket.
   *
   * @param lineId the order line
   * @param itemName the dish
   * @param quantity how many
   * @param choices the choices made, such as "Large"
   * @param specialInstructions the customer's note for the line; empty for none
   * @param stationId the station that makes it; absent when it is for expo alone
   * @param done whether a cook marked it done or its station bumped the ticket
   * @param change what the order's last change did to it; absent for nothing
   * @param quantityBefore how many there were before that; absent when that did not change
   * @param seat the guest's place at the table; absent for a dish that the table shares
   * @param course the course it is served with; absent for none
   * @param sentAt when staff sent its course; absent for a dish to be made since the order came
   * @param icon the icon at its right, from the dish or its category; absent for none
   * @param color the color of the dish and its comments, from the dish or its category; absent for
   *     none
   * @param slow whether it takes longer than most, by the dish or its category
   * @param spiceLevel how spicy it was ordered, as chilis
   */
  public record KitchenLine(
      UUID lineId,
      String itemName,
      int quantity,
      List<String> choices,
      String specialInstructions,
      UUID stationId,
      boolean done,
      @Schema(description = "What the order's last change did to the line; absent for nothing")
          OrderView.LineChange.Kind change,
      @Schema(description = "How many there were before that; absent when that did not change")
          Integer quantityBefore,
      @Schema(
              description =
                  "The guest's place at the table; absent for a dish that the table shares")
          Integer seat,
      @Schema(description = "The course it is served with; absent for none")
          OrderResponse.LineCourse course,
      @Schema(
              description =
                  "When staff sent its course; absent for a dish to be made since the order came")
          Instant sentAt,
      @Schema(description = "The icon that the dish or its category has now; absent for none")
          KitchenIcon icon,
      @Schema(description = "The color that the dish or its category has now; absent for none")
          KitchenColor color,
      @Schema(description = "Whether the dish takes longer than most, so a cook starts it first")
          boolean slow,
      @Schema(
              description =
                  "How spicy it was ordered, 0 to 3 chilis: what the menu has for the choice made,"
                      + " or for a note that says a spice level, such as Medium")
          int spiceLevel) {

    static KitchenLine of(KitchenTickets.Line ticketLine) {
      return of(ticketLine.line(), ticketLine.done(), ticketLine.look(), ticketLine.spiceLevel());
    }

    static KitchenLine of(OrderView.Line line, boolean done, KitchenMark look, int spiceLevel) {
      return new KitchenLine(
          line.id(),
          line.itemName(),
          line.quantity(),
          line.counted().stream().map(choice -> choice.choiceName()).toList(),
          line.specialInstructions(),
          line.station().map(station -> station.id()).orElse(null),
          done,
          line.change().map(OrderView.LineChange::kind).orElse(null),
          line.change().map(OrderView.LineChange::quantityBefore).orElse(null),
          line.service().seat().orElse(null),
          line.service().course().map(OrderResponse.LineCourse::of).orElse(null),
          line.service().sentAt().orElse(null),
          look.icon().orElse(null),
          look.color().orElse(null),
          look.isSlow(),
          spiceLevel);
    }
  }

  /**
   * A station's part of a ticket.
   *
   * @param stationId the station
   * @param name its name when the order was placed
   * @param bumpedAt when it finished; absent while it works on it
   * @param kitchenAt when it starts an order for later before the others do; absent when it starts
   *     with them (KAN-452)
   */
  public record KitchenStationPart(
      UUID stationId,
      String name,
      Instant bumpedAt,
      @Schema(
              description =
                  "When it starts an order for later before the others, for a dish that takes"
                      + " longer; absent when it starts with them")
          Instant kitchenAt) {

    static KitchenStationPart of(StationPart part) {
      return new KitchenStationPart(
          part.station().id(),
          part.station().name(),
          part.bumpedAt().orElse(null),
          part.startsAt().orElse(null));
    }
  }

  /** The answers every change of a ticket shares, in the OpenAPI document. */
  @Documented
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @ApiResponse(
      responseCode = "200",
      description = "The ticket now",
      content = @Content(schema = @Schema(implementation = KitchenTicketResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such order, or the order no such line",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "The location has not accepted the order yet, or the order is for much later and this"
              + " would start it or make it ready",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @interface TicketResponses {}

  /** The answer for a station that makes nothing of the order, in the OpenAPI document. */
  @Documented
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @ApiResponse(
      responseCode = "422",
      description = "The station makes nothing of the order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @interface StationNotOnOrder {}
}
