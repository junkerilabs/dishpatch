package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.PushPreferences;
import dev.manish.dishpatch.notification.application.PushPreferences.Preferences;
import dev.manish.dishpatch.notification.domain.QuietHours;
import dev.manish.dishpatch.notification.domain.StaffChoice;
import dev.manish.dishpatch.notification.domain.StaffEvent;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the signed-in member of the team wants to hear about on their phones, at each location where
 * they work, and when their phones stay quiet (KAN-371). Everything is off until they turn it on.
 */
@RestController
@RequestMapping("/api/v1/me/push-preferences")
@PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
public class PushPreferenceController {

  private final PushPreferences preferences;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param preferences reads and changes the choices
   * @param managedLocations the locations a person works at
   */
  public PushPreferenceController(PushPreferences preferences, ManagedLocations managedLocations) {
    this.preferences = preferences;
    this.managedLocations = managedLocations;
  }

  /**
   * The caller's choices.
   *
   * @param accessToken the signed-in person
   * @return the choices
   */
  @GetMapping
  @Operation(
      operationId = "getPushPreferences",
      summary = "Read what the caller is told about on their phones")
  public PushPreferencesBody getPushPreferences(@AuthenticationPrincipal Jwt accessToken) {
    return PushPreferencesBody.of(preferences.of(person(accessToken)));
  }

  /**
   * Replaces the caller's choices.
   *
   * @param request all of the choices; what is left out is off
   * @param accessToken the signed-in person
   * @return the stored choices
   */
  @PutMapping
  @Operation(
      operationId = "changePushPreferences",
      summary = "Choose what the caller is told about on their phones, and when not")
  public PushPreferencesBody changePushPreferences(
      @Valid @RequestBody PushPreferencesBody request, @AuthenticationPrincipal Jwt accessToken) {
    return PushPreferencesBody.of(
        preferences.change(
            person(accessToken),
            request.locations().stream()
                .flatMap(location ->
                    location.events().stream()
                        .map(event -> new StaffChoice(location.locationId(), event)))
                .collect(Collectors.toUnmodifiableSet()),
            Optional.ofNullable(request.quietHours()).map(QuietHoursBody::hours)));
  }

  private StaffMember person(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * What someone is told about on their phones.
   *
   * @param locations the events at each location; a location without any is left out
   * @param quietHours when their phones stay quiet; absent for never
   */
  @Schema(name = "PushPreferences")
  public record PushPreferencesBody(
      @NotNull @Size(max = 200) List<@NotNull @Valid LocationChoices> locations,
      @Valid QuietHoursBody quietHours) {

    static PushPreferencesBody of(Preferences stored) {
      Map<UUID, Set<StaffEvent>> byLocation =
          stored.choices().stream()
              .collect(
                  Collectors.groupingBy(
                      StaffChoice::locationId,
                      TreeMap::new,
                      Collectors.mapping(StaffChoice::event, Collectors.toSet())));
      return new PushPreferencesBody(
          byLocation.entrySet().stream()
              .map(entry -> new LocationChoices(entry.getKey(), entry.getValue()))
              .toList(),
          stored.quietHours().map(QuietHoursBody::of).orElse(null));
    }
  }

  /**
   * What someone is told about at one location.
   *
   * @param locationId the location
   * @param events what they are told about there; {@code CARD_DISPUTE} is for owners
   */
  @Schema(name = "PushLocationChoices")
  public record LocationChoices(
      @NotNull UUID locationId, @NotNull Set<@NotNull StaffEvent> events) {}

  /**
   * When someone's phones stay quiet. Messages that would come then are not sent later either.
   *
   * @param startsAt the first quiet minute
   * @param endsAt when messages come again; before the start, it is the next day's
   * @param timeZone the IANA zone both are in
   */
  @Schema(name = "PushQuietHours")
  public record QuietHoursBody(
      @NotNull @Schema(type = "string", example = "22:00:00") LocalTime startsAt,
      @NotNull @Schema(type = "string", example = "07:00:00") LocalTime endsAt,
      @NotNull @Size(max = 64) String timeZone) {

    static QuietHoursBody of(QuietHours hours) {
      return new QuietHoursBody(hours.startsAt(), hours.endsAt(), hours.timeZone().getId());
    }

    QuietHours hours() {
      if (startsAt.equals(endsAt)) {
        throw new DomainException(
            PlatformErrorCode.VALIDATION_FAILED,
            "Quiet hours must start and end at different times");
      }
      try {
        return new QuietHours(startsAt, endsAt, ZoneId.of(timeZone));
      } catch (DateTimeException unknown) {
        throw new DomainException(
            PlatformErrorCode.VALIDATION_FAILED, "No such time zone: use a name like Europe/Paris");
      }
    }
  }
}
