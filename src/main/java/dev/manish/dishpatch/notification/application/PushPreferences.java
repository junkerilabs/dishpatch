package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.QuietHours;
import dev.manish.dishpatch.notification.domain.StaffChoice;
import dev.manish.dishpatch.notification.infrastructure.PushChoices;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What someone on the team wants to hear about on their phones, and when not (KAN-371). */
@Service
public class PushPreferences {

  private final PushChoices choices;
  private final Locations locations;

  /**
   * Creates the service.
   *
   * @param choices the stored choices
   * @param locations the restaurant's locations
   */
  PushPreferences(PushChoices choices, Locations locations) {
    this.choices = choices;
    this.locations = locations;
  }

  /**
   * A person's choices at the locations where they work.
   *
   * @param person the signed-in person
   * @return the choices; all off until they turn some on
   */
  @Transactional(readOnly = true)
  public Preferences of(StaffMember person) {
    return new Preferences(
        choices.of(person.userId()).stream()
            .filter(choice -> person.worksAt(choice.locationId()))
            .toList(),
        choices.quietHoursOf(person.userId()));
  }

  /**
   * Replaces a person's choices.
   *
   * @param person the signed-in person
   * @param chosen what they want to hear about
   * @param quietHours when their phones stay quiet, or empty for never
   * @return the stored choices
   * @throws DomainException when they do not work at a location, it does not exist, or they are no
   *     owner and ask for what only owners see
   */
  @Transactional
  public Preferences change(
      StaffMember person, Set<StaffChoice> chosen, Optional<QuietHours> quietHours) {
    for (StaffChoice choice : chosen) {
      person.requireWorksAt(choice.locationId());
      if (choice.event().ownersOnly() && !person.owner()) {
        throw new DomainException(
            NotificationErrorCode.PUSH_EVENT_OWNERS_ONLY,
            "Card disputes are the owners' to answer, so only they are told");
      }
    }
    boolean allExist =
        chosen.stream().map(StaffChoice::locationId).distinct().allMatch(locations::exists);
    if (!allExist) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    choices.replace(person.userId(), chosen);
    choices.quieten(person.userId(), quietHours);
    return of(person);
  }

  /**
   * What someone wants to hear about.
   *
   * @param choices the events at each location
   * @param quietHours when their phones stay quiet
   */
  public record Preferences(List<StaffChoice> choices, Optional<QuietHours> quietHours) {}
}
