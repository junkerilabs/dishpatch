package dev.manish.dishpatch.notification.domain;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One message to one phone. It names an order by its number and says what happened, never who it is
 * for: it is read on a locked screen and passes through the push services.
 *
 * @param pushToken what the push service calls the app on the phone
 * @param title the first line
 * @param body the second line
 * @param data what the app opens when the message is tapped
 * @param sound the name of the app's own sound it arrives with; empty for the phone's usual one
 */
public record PushMessage(
    String pushToken, String title, String body, Map<String, String> data, Optional<String> sound) {

  /** Requires every part. */
  public PushMessage {
    Objects.requireNonNull(pushToken, "pushToken");
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(body, "body");
    Objects.requireNonNull(sound, "sound");
    data = Map.copyOf(data);
  }

  /** Leaves out the token, which is enough to write to the phone. */
  @Override
  public String toString() {
    return "PushMessage[title=%s]".formatted(title);
  }
}
