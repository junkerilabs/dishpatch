package dev.manish.dishpatch.notification.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The service that carries messages to phones (KAN-371). The application has none until one is
 * configured, and then sends nothing. All of a call's messages are for one app.
 */
public interface PushSender {

  /**
   * Hands messages over.
   *
   * @param messages the messages
   * @return what became of each, in the same order
   * @throws RuntimeException when the service did not take them; they can be sent again
   */
  List<Handover> send(List<PushMessage> messages);

  /**
   * The messages handed over earlier whose phone no longer has the app.
   *
   * @param receipts the receipts of {@link Handover}s, from about 15 minutes ago
   * @return those of them whose token is dead
   * @throws RuntimeException when the service did not answer; it can be asked again
   */
  Set<String> deadAmong(Collection<String> receipts);

  /**
   * What became of one message.
   *
   * @param receipt what to ask the service about later, or empty when it did not take the message
   * @param dead whether the phone no longer has the app
   */
  record Handover(Optional<String> receipt, boolean dead) {}
}
