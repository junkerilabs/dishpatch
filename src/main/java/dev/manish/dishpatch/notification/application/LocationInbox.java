package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Where a location's own notices go, such as a new reservation (KAN-305): its contact email, or the
 * restaurant's owner while it has none, so that no notice is lost.
 */
@Component
class LocationInbox {

  private final LocationProfiles locations;
  private final OwnerContacts owners;

  /**
   * Creates the lookup.
   *
   * @param locations the locations' contact emails
   * @param owners the restaurant's owners
   */
  LocationInbox(LocationProfiles locations, OwnerContacts owners) {
    this.locations = locations;
    this.owners = owners;
  }

  /**
   * A location's address for notices.
   *
   * @param locationId the location
   * @return the address, or empty when neither the location nor an active owner has one
   */
  Optional<String> of(UUID locationId) {
    return locations
        .contactEmail(locationId)
        .or(() ->
            owners.activeOwnerIds().stream()
                .findFirst()
                .flatMap(owners::activeOwner)
                .map(OwnerContact::email));
  }
}
