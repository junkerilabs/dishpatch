package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.TillDeliveryServices;
import dev.manish.dishpatch.identity.application.DeviceLimits;
import dev.manish.dishpatch.identity.application.Devices;
import dev.manish.dishpatch.identity.application.Devices.Pairing;
import dev.manish.dishpatch.identity.application.Devices.PairingCode;
import dev.manish.dishpatch.identity.application.KitchenLinkTimes;
import dev.manish.dishpatch.identity.application.KitchenLinkTimes.KitchenLink;
import dev.manish.dishpatch.identity.application.ProgramCheckIns;
import dev.manish.dishpatch.identity.application.StaffPins;
import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.validation.PlainText;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tills and kitchen screens, signed in as themselves (KAN-362). A manager signs in on the device
 * once and pairs it with their own token, or types a code from the admin there (KAN-386); the
 * device keeps the credential this answers and uses it to get access tokens of its own.
 */
@RestController
public class DeviceController {

  private static final String LOCATION_DEVICES = "/api/v1/admin/locations/{locationId}/devices";

  private final Devices devices;
  private final DeviceLimits limits;
  private final StaffPins pins;
  private final KitchenLinkTimes kitchenLinks;
  private final TillDeliveryServices deliveryServices;
  private final ProgramCheckIns programs;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param devices pairs, lists and unpairs devices and signs them in
   * @param limits how many devices a location may have
   * @param pins unlocks PIN entry on a device
   * @param kitchenLinks reads what brings a location's orders to its kitchen
   * @param deliveryServices reads whether a location's tills offer a delivery service
   * @param programs keeps when the paired programs were heard
   * @param managedLocations reads the locations a manager works at
   */
  public DeviceController(
      Devices devices,
      DeviceLimits limits,
      StaffPins pins,
      KitchenLinkTimes kitchenLinks,
      TillDeliveryServices deliveryServices,
      ProgramCheckIns programs,
      ManagedLocations managedLocations) {
    this.devices = devices;
    this.limits = limits;
    this.pins = pins;
    this.kitchenLinks = kitchenLinks;
    this.deliveryServices = deliveryServices;
    this.programs = programs;
    this.managedLocations = managedLocations;
  }

  /**
   * Pairs a device to a location.
   *
   * @param locationId the location
   * @param request its name and kind
   * @param accessToken the manager's or owner's token
   * @return the device and its credential, shown this once
   */
  @PostMapping(LOCATION_DEVICES)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      summary = "Pair a till or a kitchen screen to a location",
      description =
          "Call it on the device itself. Keep the credential there, in its protected storage: it is"
              + " answered this once, and it signs the device in until someone unpairs it.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = PairingResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "DEVICE_LIMIT_REACHED: an operator can allow the location more devices."
              + " PROGRAM_ALREADY_PAIRED: the location has a link of this kind",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<PairingResponse> pairDevice(
      @PathVariable UUID locationId,
      @Valid @RequestBody PairDeviceRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    Pairing pairing =
        devices.pair(
            locationId, request.name(), request.kind(), UUID.fromString(accessToken.getSubject()));
    return paired(pairing);
  }

  /**
   * Makes a code to type on a new device, which pairs it.
   *
   * @param locationId the location
   * @param request the device's name and kind
   * @param accessToken the manager's or owner's token
   * @return the code, shown this once
   */
  @PostMapping("/api/v1/admin/locations/{locationId}/device-pairing-codes")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      summary = "Make a code that pairs a till or a kitchen screen",
      description =
          "Show it to the person at the device, who types it there. It works once, for 15 minutes,"
              + " and is answered this once.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = PairingCodeResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "DEVICE_LIMIT_REACHED: an operator can allow the location more devices."
              + " PROGRAM_ALREADY_PAIRED: the location has a link of this kind",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<PairingCodeResponse> makeDevicePairingCode(
      @PathVariable UUID locationId,
      @Valid @RequestBody PairDeviceRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    PairingCode made =
        devices.makeCode(
            locationId, request.name(), request.kind(), UUID.fromString(accessToken.getSubject()));
    return ResponseEntity.status(HttpStatus.CREATED)
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new PairingCodeResponse(made.code(), made.expiresAt()));
  }

  /**
   * Pages the devices paired to a location, by name.
   *
   * @param locationId the location
   * @param pageable the page number and size; any sort is ignored
   * @param accessToken the manager's or owner's token
   * @return one page of devices
   */
  @GetMapping(LOCATION_DEVICES)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Page the devices paired to a location, by name")
  public PagedModel<DeviceResponse> listDevices(
      @PathVariable UUID locationId,
      @ParameterObject Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    return new PagedModel<>(devices.at(locationId, pageable).map(DeviceResponse::from));
  }

  /**
   * How many devices a location may have, and has. Only an operator changes the limit.
   *
   * @param locationId the location
   * @param accessToken the manager's or owner's token
   * @return the limit and how many devices are paired
   */
  @GetMapping("/api/v1/admin/locations/{locationId}/device-limit")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Read how many tills and kitchen screens a location may have")
  public DeviceLimitResponse getDeviceLimit(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    return DeviceLimitResponse.from(limits.at(locationId));
  }

  /**
   * Unpairs a device, which signs it out for good.
   *
   * @param locationId the location
   * @param deviceId the device
   * @param accessToken the manager's or owner's token
   * @return an empty 204
   */
  @DeleteMapping(LOCATION_DEVICES + "/{deviceId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Unpair a device, which signs it out for good")
  @ApiResponse(responseCode = "204", description = "The device's next request is refused")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such device paired",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> unpairDevice(
      @PathVariable UUID locationId,
      @PathVariable UUID deviceId,
      @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    devices.unpair(locationId, deviceId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Lets people enter PINs on a device again, after wrong ones locked it.
   *
   * @param locationId the location
   * @param deviceId the device
   * @param accessToken the manager's or owner's token
   * @return an empty 204
   */
  @DeleteMapping(LOCATION_DEVICES + "/{deviceId}/pin-lock")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Unlock PIN entry on a device after wrong PINs locked it")
  @ApiResponse(responseCode = "204", description = "People can enter PINs there")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such device paired",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> unlockDevicePins(
      @PathVariable UUID locationId,
      @PathVariable UUID deviceId,
      @AuthenticationPrincipal Jwt accessToken) {
    requireManages(accessToken, locationId);
    pins.unlock(locationId, deviceId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Pairs the device that calls it with a code from the admin. It needs no CSRF token: the code is
   * in the body, and no cookie is read or set.
   *
   * @param request the code as typed
   * @return the device and its credential, shown this once
   */
  @PostMapping("/api/v1/auth/device/pairing")
  @PermitAll
  @Operation(
      summary = "Pair this device with a code from the admin",
      description =
          "Call it on the device itself. Keep the credential there, in its protected storage: it is"
              + " answered this once, and it signs the device in until someone unpairs it.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = PairingResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "INVALID_PAIRING_CODE: the code is unknown, too old or was used already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "DEVICE_LIMIT_REACHED: an operator can allow the location more devices."
              + " PROGRAM_ALREADY_PAIRED: the location has a link of this kind",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<PairingResponse> pairWithCode(
      @Valid @RequestBody PairWithCodeRequest request) {
    return paired(devices.pairWithCode(request.code()));
  }

  /**
   * Signs a paired device in with its credential. It needs no CSRF token: the credential is in the
   * body, and no cookie is read or set.
   *
   * @param request the credential
   * @return an access token for the device
   */
  @PostMapping("/api/v1/auth/device")
  @PermitAll
  @Operation(
      summary = "Get an access token for a paired device",
      description =
          "Ask again before the token expires. The credential stays the same. 401 with"
              + " DEVICE_NOT_PAIRED means the device was unpaired and has to be paired again.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = DeviceTokenResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<DeviceTokenResponse> signInDevice(
      @Valid @RequestBody DeviceSignInRequest request) {
    IssuedAccessToken token = devices.signIn(request.credential());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new DeviceTokenResponse(token.value(), "Bearer", token.expiresAt()));
  }

  /**
   * What the calling device is paired as.
   *
   * @param accessToken the device's own token
   * @return the device
   */
  @GetMapping("/api/v1/device")
  @PreAuthorize(
      "hasAnyRole('DEVICE_TILL', 'DEVICE_KITCHEN', 'DEVICE_TILL_LINK', 'DEVICE_ORDER_READER')")
  @Operation(summary = "Read what this device is paired as")
  public DeviceResponse getThisDevice(@AuthenticationPrincipal Jwt accessToken) {
    Device device = devices.paired(UUID.fromString(accessToken.getSubject()));
    return DeviceResponse.from(device)
        .withFeatures(
            featuresAt(device.getLocationId()),
            kitchenLinks.at(device.getLocationId()).map(KitchenLinkResponse::from).orElse(null));
  }

  // A till from before the services could be chosen shows all three while it reads this one.
  private List<DeviceFeature> featuresAt(UUID locationId) {
    boolean deliveryServicesUsed = deliveryServices.usedAt(locationId);
    return Stream.of(DeviceFeature.values())
        .filter(
            feature -> feature != DeviceFeature.DELIVERY_SERVICE_PAYMENTS || deliveryServicesUsed)
        .toList();
  }

  /**
   * Hears from a paired program that it runs.
   *
   * @param request what keeps it from working
   * @param program the program's own token
   * @return an empty 204
   */
  @PostMapping("/api/v1/device/check-ins")
  @PreAuthorize("hasAnyRole('DEVICE_TILL', 'DEVICE_TILL_LINK', 'DEVICE_ORDER_READER')")
  @Operation(
      operationId = "checkInProgram",
      summary = "Say that this program runs",
      description =
          "For the program beside a till that is not ours and the one that reads order emails. Call"
              + " it every minute, with the problem while there is one, such as a mailbox that"
              + " can't be reached. When it stays quiet or in trouble for five minutes during"
              + " opening hours, the location's screens show a warning and the owners get an"
              + " email.")
  @ApiResponse(responseCode = "204", description = "Noted")
  public ResponseEntity<Void> checkInProgram(
      @Valid @RequestBody CheckInRequest request, @AuthenticationPrincipal Jwt program) {
    programs.checkIn(
        UUID.fromString(program.getSubject()),
        request.problem(),
        request.takesOrders(),
        request.ordersSince());
    return ResponseEntity.noContent().build();
  }

  /**
   * Unpairs the till that the caller entered their PIN on, which signs it out for good.
   *
   * @param accessToken the manager's or owner's token from their PIN
   * @return an empty 204
   */
  @DeleteMapping("/api/v1/device")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "unpairThisDevice",
      summary = "Unpair the till that a manager entered their PIN on")
  @ApiResponse(responseCode = "204", description = "The till's next request is refused")
  @ApiResponse(
      responseCode = "404",
      description = "The caller is on no paired till",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> unpairThisDevice(@AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    UUID till =
        staff
            .till()
            .orElseThrow(() ->
                new DomainException(PlatformErrorCode.NOT_FOUND, "You are on no paired till"));
    // A PIN opens one location only: the till's own.
    devices.unpair(staff.locationIds().iterator().next(), till);
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<PairingResponse> paired(Pairing pairing) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new PairingResponse(DeviceResponse.from(pairing.device()), pairing.credential()));
  }

  private void requireManages(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  /**
   * A device to pair.
   *
   * @param name what the restaurant calls it, such as Front counter
   * @param kind what it is for
   */
  public record PairDeviceRequest(
      @NotBlank @Size(max = Device.MAX_NAME) @Pattern(regexp = PlainText.ONE_LINE) String name,
      @NotNull DeviceKind kind) {}

  /**
   * A program that runs.
   *
   * @param problem what keeps it from working
   * @param takesOrders whether it puts our orders into the till beside it; yes when left out
   * @param ordersSince from when on, when somebody switched that on; left out for since it was
   *     paired
   */
  public record CheckInRequest(
      @Schema(
              description =
                  "What keeps it from working, for staff to read; leave it out when it works",
              example = "The mailbox refuses the password")
          @Size(max = 200) @Pattern(regexp = PlainText.ONE_LINE) String problem,
      @Schema(
              description =
                  "Whether it puts the restaurant's orders into the till beside it; yes when left"
                      + " out. While it doesn't, none of them waits for a person")
          Boolean takesOrders,
      @Schema(
              description =
                  "Since when it does, if somebody switched it on; left out for since it was"
                      + " paired. Earlier orders are not listed")
          Instant ordersSince) {}

  /**
   * A code to type on a device.
   *
   * @param code the code
   * @param expiresAt when it stops working
   */
  public record PairingCodeResponse(
      @Schema(example = "K7QPM-4MXDT") String code, Instant expiresAt) {

    @Override
    public String toString() {
      return "PairingCodeResponse[expiresAt=" + expiresAt + "]";
    }
  }

  /**
   * A code as typed on a device.
   *
   * @param code the code, with or without its dash, in any case
   */
  public record PairWithCodeRequest(
      @NotBlank @Size(max = 20) @Schema(example = "K7QPM-4MXDT") String code) {

    @Override
    public String toString() {
      return "PairWithCodeRequest[]";
    }
  }

  /**
   * A paired device.
   *
   * @param id the device
   * @param locationId the location it is paired to
   * @param name what the restaurant calls it
   * @param kind what it is for
   * @param pairedAt when it was paired
   * @param pairedByName who paired it
   * @param lastSeenAt when it last signed in, absent when it never did
   * @param pinLockedAt when wrong PINs locked PIN entry on it, absent while people can enter PINs
   * @param features what this server can do for a till; only when the device asks about itself
   * @param kitchenLink what brings the location's orders to its kitchen, absent when nothing says
   *     that it does; only when the device asks about itself (KAN-462)
   */
  public record DeviceResponse(
      UUID id,
      UUID locationId,
      String name,
      DeviceKind kind,
      Instant pairedAt,
      String pairedByName,
      @Schema(description = "A device that is on signs in every few minutes") Instant lastSeenAt,
      @Schema(description = "Set while PIN entry is locked after too many wrong PINs")
          Instant pinLockedAt,
      @Schema(
              description =
                  "What this server can do for a till that earlier ones could not. Only when the"
                      + " device asks about itself; an app ignores a word it doesn't know")
          List<DeviceFeature> features,
      @Schema(
              description =
                  "The program that brings this location's orders to its kitchen. Absent when"
                      + " there is none. Only when the device asks about itself")
          KitchenLinkResponse kitchenLink) {

    DeviceResponse withFeatures(
        List<DeviceFeature> offered, @Nullable KitchenLinkResponse kitchen) {
      return new DeviceResponse(
          id,
          locationId,
          name,
          kind,
          pairedAt,
          pairedByName,
          lastSeenAt,
          pinLockedAt,
          offered,
          kitchen);
    }

    static DeviceResponse from(Device device) {
      return new DeviceResponse(
          device.getId(),
          device.getLocationId(),
          device.getName(),
          device.getKind(),
          device.getCreatedAt(),
          device.getPairedBy().getName(),
          device.getLastSeenAt().orElse(null),
          device.getPinLockedAt().orElse(null),
          null,
          null);
    }
  }

  /**
   * What brings a location's orders to its kitchen.
   *
   * @param name what the restaurant calls it
   * @param since when it was paired; it says nothing of earlier orders
   * @param heardAt when it last said that it is running, which it does every 15 seconds
   */
  public record KitchenLinkResponse(String name, Instant since, Instant heardAt) {

    static KitchenLinkResponse from(KitchenLink link) {
      return new KitchenLinkResponse(link.name(), link.since(), link.heardAt());
    }
  }

  /** What a till may offer only where the server can do it, since apps and servers update apart. */
  public enum DeviceFeature {
    /** Changing an order that staff took, until it is paid; PART_PAYMENTS says whether after. */
    CHANGE_ORDERS,
    /** Selling an item with a name and price of its own. */
    CUSTOM_ITEMS,
    /** Recording a card charged on the restaurant's own machine. */
    CARD_MACHINE_PAYMENTS,
    /** Finding a customer of the location. */
    CUSTOMER_SEARCH,
    /** Sending in an order that the till took while it had no connection. */
    OFFLINE_ORDERS,
    /** Following the location's orders as they change, also while nobody is signed in. */
    ORDER_EVENTS,
    /** Emailing an order's receipt to the guest who gave an address. */
    EMAIL_RECEIPTS,
    /** Seeing and testing the location's printers, and unpairing the till itself. */
    DEVICE_SETTINGS,
    /**
     * Recording an order that a guest paid to Grubhub, DoorDash or Uber Eats. Only where a manager
     * switched one of them on.
     */
    DELIVERY_SERVICE_PAYMENTS,
    /** Taking payment with the ways to pay that the location's managers added. */
    CUSTOM_TENDERS,
    /** Sending orders that were made somewhere else, with the device's own token (KAN-436). */
    EXTERNAL_ORDERS,
    /** Hearing from the program that brings orders to the kitchen which ones are there. */
    KITCHEN_RECEIPTS,
    /** Taking back an order's last move, such as ready or served by mistake. */
    UNDO_STATUS,
    /** Seating guests at tables and sending their dishes to the kitchen course by course. */
    TABLE_SERVICE,
    /**
     * Keeping the list of the orders that still have to go into a till that is not ours, for the
     * program beside it (KAN-439).
     */
    OTHER_TILL_ORDERS,
    /** Clocking in and out, also while the till has no connection (KAN-495). */
    TIME_CLOCK,
    /** Being told the number that an order has in another till (KAN-453). */
    TILL_NUMBERS,
    /**
     * Taking an order's total in several payments, recording a tip on a card, putting right how a
     * payment was made, and changing an order that is paid.
     */
    PART_PAYMENTS,
    /** Keeping who called, for a location that switched caller ID on. */
    CALLER_ID,
    /** Taking an order that the restaurant delivers (KAN-488). */
    DELIVERY_ORDERS,
    /** Showing what a found customer had before, and where it was delivered (KAN-494). */
    CUSTOMER_ORDERS,
    /** Pausing the location's online orders, and showing that they are (KAN-497). */
    PAUSE_ONLINE_ORDERS,
    /** Emailing a receipt to an address that is given for it only (KAN-493). */
    EMAIL_RECEIPT_TO,
    /** Showing and printing the day's sales by person and by dish (KAN-496). */
    DAY_SALES,
    /** Opening the till's last closed drawer again (KAN-498). */
    REOPEN_DRAWER,
    /** Choosing an extra more than once, and leaving something out of a dish (KAN-503). */
    REPEATS_AND_WITHOUT,
    /** Taking something off one dish of an order, giving it away or typing another price. */
    LINE_DISCOUNTS,
    /** Leaving the sales tax off an order for a buyer who is exempt from it. */
    TAX_EXEMPTIONS,
    /** Using a guest's points, a reward or a coupon on an order that staff took. */
    REWARDS,
    /** Selling the restaurant's gift cards and taking them for orders. */
    GIFT_CARDS,
    /** Charging a guest's card on a Stripe reader at the counter (KAN-374). */
    CARD_READERS
  }

  /**
   * A new pairing.
   *
   * @param device the device
   * @param credential what signs the device in from now on
   */
  public record PairingResponse(DeviceResponse device, String credential) {

    @Override
    public String toString() {
      return "PairingResponse[device=" + device + "]";
    }
  }

  /**
   * A device's credential.
   *
   * @param credential the value it got when it was paired
   */
  public record DeviceSignInRequest(@NotBlank @Size(max = 100) String credential) {

    @Override
    public String toString() {
      return "DeviceSignInRequest[]";
    }
  }

  /**
   * A device's access token.
   *
   * @param accessToken the bearer token for API calls
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   */
  public record DeviceTokenResponse(String accessToken, String tokenType, Instant expiresAt) {

    @Override
    public String toString() {
      return "DeviceTokenResponse[expiresAt=" + expiresAt + "]";
    }
  }
}
