package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationConnectionCheck;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import java.util.UUID;

/**
 * Checks a location's DoorDash access key (KAN-145) by asking for a delivery that does not exist:
 * DoorDash answers "unknown" only to a key it accepts, and nothing is booked. DoorDash has no way
 * to check the webhook value, so the answer says so.
 */
class DoorDashConnectionCheck implements IntegrationConnectionCheck {

  private final DoorDashDrive doorDash;

  DoorDashConnectionCheck(DoorDashDrive doorDash) {
    this.doorDash = doorDash;
  }

  @Override
  public IntegrationProvider provider() {
    return IntegrationProvider.DOORDASH;
  }

  @Override
  public ConnectionResult check(IntegrationCredentials credentials) {
    try {
      doorDash.find(credentials, "connection-test-%s".formatted(UUID.randomUUID()));
      return new ConnectionResult(
          true,
          "DoorDash accepted the access key. It can't check the webhook value: make sure the same"
              + " one is saved in DoorDash's Developer Portal.");
    } catch (DoorDashException.Unavailable unavailable) {
      return new ConnectionResult(false, "DoorDash did not answer. Try again in a few minutes.");
    } catch (DoorDashException.Refused refused) {
      return new ConnectionResult(
          false,
          refused.refusal() == Refusal.CREDENTIALS
              ? "DoorDash refused the access key. Check the developer ID, key ID and signing"
                  + " secret, and that the key is still active."
              : "DoorDash refused the check. Try again, or contact DoorDash's support.");
    }
  }
}
