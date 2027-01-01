package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.order.api.CustomerController.CustomerFavoriteResponse;
import dev.manish.dishpatch.order.api.CustomerController.CustomerOrderResponse;
import dev.manish.dishpatch.order.application.PhoneCalls;
import dev.manish.dishpatch.order.application.PhoneCalls.CallList;
import dev.manish.dishpatch.order.application.PhoneCalls.LineEvent;
import dev.manish.dishpatch.order.application.PhoneCalls.LineEventType;
import dev.manish.dishpatch.order.application.PhoneCalls.OpenedCall;
import dev.manish.dishpatch.order.application.PhoneCalls.View;
import dev.manish.dishpatch.order.domain.Caller;
import dev.manish.dishpatch.order.domain.PhoneCall;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.MaskedContact;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Caller ID at a location's tills. A till that hears the phone line reports each call with its own
 * token, so it does while nobody is signed in; who called is only for whoever entered their PIN.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}")
public class PhoneCallController {

  private static final String ON_TILL = "hasRole('STAFF') and principal.hasClaim('device')";

  /** As many as anybody scrolls through; a name or number finds the others. */
  private static final int MAX_LISTED = 100;

  private final PhoneCalls calls;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param calls the use cases
   * @param managedLocations which locations each staff member works at
   */
  public PhoneCallController(PhoneCalls calls, ManagedLocations managedLocations) {
    this.calls = calls;
    this.managedLocations = managedLocations;
  }

  /**
   * Whether the location uses caller ID.
   *
   * @param locationId the location
   * @param accessToken the caller's access token, or the till's own
   * @return the setting
   */
  @GetMapping("/caller-id")
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL')")
  @Operation(
      operationId = "getCallerId",
      summary = "Read whether a location's tills show who is calling",
      description = "Off until a manager switches it on.")
  @ApiResponse(responseCode = "200", description = "OK")
  public CallerIdSetting getCallerId(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    return new CallerIdSetting(calls.isOn(locationId));
  }

  /**
   * Switches caller ID on or off.
   *
   * @param locationId the location
   * @param request the setting
   * @param accessToken the manager's access token
   * @return the setting
   */
  @PutMapping("/caller-id")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "changeCallerId",
      summary = "Switch caller ID on or off for a location's tills",
      description = "The calls that were kept stay until they are 90 days old.")
  @ApiResponse(responseCode = "200", description = "OK")
  public CallerIdSetting changeCallerId(
      @PathVariable UUID locationId,
      @Valid @RequestBody CallerIdSetting request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    calls.turn(locationId, request.on());
    return request;
  }

  /**
   * Takes in what a till heard on the phone line.
   *
   * @param locationId the till's location
   * @param request what it heard
   * @return an empty 204
   */
  @PostMapping("/calls")
  @PreAuthorize("hasRole('DEVICE_TILL')")
  @Operation(
      operationId = "reportCall",
      summary = "Say that the location's phone rings, was answered or stopped",
      description =
          "For whatever hears the phone line. Send RINGING when a call comes in, then ANSWERED and"
              + " ENDED if it can tell. A call that ENDED without ANSWERED was missed, so leave"
              + " ENDED out when it can't tell an answered call. The same thing again, from another"
              + " till too, changes nothing.")
  @ApiResponse(responseCode = "204", description = "Noted")
  @ApiResponse(
      responseCode = "422",
      description = "The location doesn't use caller ID",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> reportCall(
      @PathVariable UUID locationId, @Valid @RequestBody CallReport request) {
    calls.heard(locationId, request.toEvent());
    return ResponseEntity.noContent().build();
  }

  /**
   * Lists the location's calls. What was typed is in the body, so no name or number ends up in an
   * address.
   *
   * @param locationId the till's location
   * @param request which calls
   * @param accessToken the staff member at the till
   * @return the calls, newest first
   */
  @PostMapping("/call-searches")
  @PreAuthorize(ON_TILL)
  @Operation(
      operationId = "searchCalls",
      summary = "List who called the location",
      description =
          "Newest first, at most 100. Numbers are whole for today's calls and for missed ones that"
              + " wait for a call back, and masked for the others; reading one call shows it.")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public CallListResponse searchCalls(
      @PathVariable UUID locationId,
      @Valid @RequestBody CallSearchRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    return CallListResponse.of(
        calls.list(
            locationId,
            request.view(),
            Optional.ofNullable(request.search()).orElse(""),
            MAX_LISTED));
  }

  /**
   * One call, with what the location knows of the caller.
   *
   * @param locationId the till's location
   * @param callId the call
   * @param accessToken the staff member at the till
   * @return the call
   */
  @GetMapping("/calls/{callId}")
  @PreAuthorize(ON_TILL)
  @Operation(
      operationId = "getCall",
      summary = "Read a call and who made it",
      description =
          "The caller's saved note, their orders at the location with this number, and their other"
              + " calls. No caller when they hid their number.")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public CallDetailResponse getCall(
      @PathVariable UUID locationId,
      @PathVariable UUID callId,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    return CallDetailResponse.of(calls.open(locationId, callId));
  }

  /**
   * Saves who the caller is.
   *
   * @param locationId the till's location
   * @param callId a call of theirs
   * @param request who they are
   * @param accessToken the staff member at the till
   * @return an empty 204
   */
  @PutMapping("/calls/{callId}/customer")
  @PreAuthorize(ON_TILL)
  @Operation(
      operationId = "saveCaller",
      summary = "Save a caller's name and a note under their number",
      description = "It replaces what was saved before, and shows at every later call of theirs.")
  @ApiResponse(responseCode = "204", description = "Saved")
  @ApiResponse(
      responseCode = "422",
      description = "The caller hid their number",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> saveCaller(
      @PathVariable UUID locationId,
      @PathVariable UUID callId,
      @Valid @RequestBody SaveCallerRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    calls.save(
        locationId,
        callId,
        request.name().strip(),
        Optional.ofNullable(request.note()).map(String::strip).filter(note -> !note.isEmpty()));
    return ResponseEntity.noContent().build();
  }

  /**
   * Notes the order taken from a call.
   *
   * @param locationId the till's location
   * @param callId the call
   * @param request the order
   * @param accessToken the staff member at the till
   * @return an empty 204
   */
  @PutMapping("/calls/{callId}/order")
  @PreAuthorize(ON_TILL)
  @Operation(
      operationId = "linkCallToOrder",
      summary = "Say which order was taken from a call",
      description = "The caller's missed calls up to then no longer wait for a call back.")
  @ApiResponse(responseCode = "204", description = "Noted")
  public ResponseEntity<Void> linkCallToOrder(
      @PathVariable UUID locationId,
      @PathVariable UUID callId,
      @Valid @RequestBody CallOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    calls.tookOrder(locationId, callId, request.orderId());
    return ResponseEntity.noContent().build();
  }

  /**
   * Notes that a missed caller was called back, or needn't be.
   *
   * @param locationId the till's location
   * @param callId the call
   * @param accessToken the staff member at the till
   * @return an empty 204
   */
  @PutMapping("/calls/{callId}/settled")
  @PreAuthorize(ON_TILL)
  @Operation(
      operationId = "settleCall",
      summary = "Say that nobody has to call a missed caller back",
      description = "It settles the caller's earlier missed calls too.")
  @ApiResponse(responseCode = "204", description = "Noted")
  public ResponseEntity<Void> settleCall(
      @PathVariable UUID locationId,
      @PathVariable UUID callId,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(accessToken, locationId);
    calls.settle(locationId, callId);
    return ResponseEntity.noContent().build();
  }

  private void requireWorksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  /**
   * Whether tills show who is calling.
   *
   * @param on true when they do
   */
  public record CallerIdSetting(@NotNull Boolean on) {}

  /**
   * What was heard on a phone line.
   *
   * @param type what
   * @param line which line, for a location with more than one
   * @param number the caller's number as the line says it; left out when they hide it
   * @param name what the phone company calls them
   * @param at when; left out for now
   */
  public record CallReport(
      @NotNull LineEventType type,
      @Schema(description = "Which line, the same each time, for a location with more than one")
          @Size(max = 40) @Pattern(regexp = ONE_LINE) String line,
      @Schema(
              example = "+14155550100",
              description =
                  "As the line says it, with or without the country code. Anything that is no"
                      + " phone number, or nothing, means that the caller hides it. With ANSWERED"
                      + " and ENDED it may be left out")
          @Size(max = 100) @Pattern(regexp = ONE_LINE) String number,
      @Schema(description = "What the phone company calls them, if it says")
          @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @Schema(description = "When it happened, for a report that comes late") Instant at) {

    LineEvent toEvent() {
      return new LineEvent(type, text(line), text(number), text(name), Optional.ofNullable(at));
    }

    private static Optional<String> text(String value) {
      return Optional.ofNullable(value).map(String::strip).filter(text -> !text.isEmpty());
    }

    /** Leaves the caller out of logs. */
    @Override
    public String toString() {
      return "CallReport[type=%s]".formatted(type);
    }
  }

  /**
   * Which calls to list.
   *
   * @param view today's, missed or earlier ones
   * @param search part of a name, a whole phone number or its last four digits; left out for all
   */
  public record CallSearchRequest(
      @NotNull View view, @Size(max = 100) @Pattern(regexp = ONE_LINE) String search) {

    /** Leaves out what was typed, which may be somebody's number. */
    @Override
    public String toString() {
      return "CallSearchRequest[view=%s]".formatted(view);
    }
  }

  /**
   * Who a caller is.
   *
   * @param name their name
   * @param note what else to know, or nothing
   */
  public record SaveCallerRequest(
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @Size(max = 300) @Pattern(regexp = LINES) String note) {

    /** Leaves the caller out of logs. */
    @Override
    public String toString() {
      return "SaveCallerRequest[]";
    }
  }

  /**
   * The order taken from a call.
   *
   * @param orderId the order
   */
  public record CallOrderRequest(@NotNull UUID orderId) {}

  /**
   * Some of the location's calls.
   *
   * @param calls the calls, newest first
   * @param more whether there are older ones
   * @param waiting how many missed calls of the last seven days wait for a call back
   */
  public record CallListResponse(List<CallResponse> calls, boolean more, int waiting) {

    static CallListResponse of(CallList list) {
      return new CallListResponse(
          list.calls().stream()
              .map(call ->
                  CallResponse.of(
                      call,
                      list.now(),
                      !call.startedAt().isBefore(list.today())
                          || call.waitsForCallBack(list.now())))
              .toList(),
          list.more(),
          list.waiting());
    }
  }

  /**
   * A call.
   *
   * @param id the call
   * @param state how it went
   * @param phone the caller's number, perhaps all but its last four digits hidden; absent when they
   *     hid it
   * @param name who they are, when known
   * @param nameSource where the name is from
   * @param line which line rang, for a location with more than one
   * @param startedAt when it rang
   * @param answeredAt when somebody picked up, when known
   * @param endedAt when it ended, when known
   * @param waitsForCallBack whether it was missed and nobody settled it
   * @param settledAt since when a missed caller needs no call back
   * @param callerOrders how many orders the location has with the number
   * @param orderId the order taken from it
   * @param orderNumber that order's number
   * @param orderTotal what it came to
   * @param currency the currency of the total
   */
  public record CallResponse(
      UUID id,
      PhoneCall.State state,
      String phone,
      String name,
      PhoneCall.NameSource nameSource,
      String line,
      Instant startedAt,
      Instant answeredAt,
      Instant endedAt,
      boolean waitsForCallBack,
      Instant settledAt,
      int callerOrders,
      UUID orderId,
      String orderNumber,
      BigDecimal orderTotal,
      String currency) {

    static CallResponse of(PhoneCall call, Instant now, boolean whole) {
      return new CallResponse(
          call.id(),
          call.state(now),
          call.phone().map(phone -> whole ? phone : MaskedContact.phone(phone)).orElse(null),
          call.name().orElse(null),
          call.nameSource().orElse(null),
          call.line().orElse(null),
          call.startedAt(),
          call.answeredAt().orElse(null),
          call.endedAt().orElse(null),
          call.waitsForCallBack(now),
          call.settledAt().orElse(null),
          call.callerOrders(),
          call.order().map(PhoneCall.TakenOrder::id).orElse(null),
          call.order().map(PhoneCall.TakenOrder::number).orElse(null),
          call.order().map(PhoneCall.TakenOrder::total).orElse(null),
          call.order().map(PhoneCall.TakenOrder::currency).orElse(null));
    }

    /** Leaves the caller out of logs. */
    @Override
    public String toString() {
      return "CallResponse[id=%s]".formatted(id);
    }
  }

  /**
   * A call with who made it.
   *
   * @param call the call, with the whole number
   * @param caller what the location knows of them; absent when they hid their number
   */
  public record CallDetailResponse(CallResponse call, CallerResponse caller) {

    static CallDetailResponse of(OpenedCall opened) {
      return new CallDetailResponse(
          CallResponse.of(opened.call(), opened.now(), true),
          opened.caller().map(caller -> CallerResponse.of(caller, opened.now())).orElse(null));
    }
  }

  /**
   * What the location knows of a caller.
   *
   * @param note what staff wrote down
   * @param orders how many orders with this number count as sales
   * @param firstOrderAt when the first was placed
   * @param regular whether they ordered at least three times in the last six months
   * @param favorites what they order most
   * @param recentOrders their latest orders, newest first, cancelled ones too
   * @param calls their latest calls, newest first, this one included
   */
  public record CallerResponse(
      String note,
      int orders,
      Instant firstOrderAt,
      boolean regular,
      List<CustomerFavoriteResponse> favorites,
      List<CustomerOrderResponse> recentOrders,
      List<CallResponse> calls) {

    static CallerResponse of(Caller caller, Instant now) {
      return new CallerResponse(
          caller.note().orElse(null),
          caller.orders(),
          caller.firstOrderAt().orElse(null),
          caller.regular(),
          caller.favorites().stream().map(CustomerFavoriteResponse::of).toList(),
          caller.recentOrders().stream().map(CustomerOrderResponse::of).toList(),
          caller.calls().stream().map(call -> CallResponse.of(call, now, true)).toList());
    }

    /** Leaves the note out of logs. */
    @Override
    public String toString() {
      return "CallerResponse[orders=%d]".formatted(orders);
    }
  }
}
