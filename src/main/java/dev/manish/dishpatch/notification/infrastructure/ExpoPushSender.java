package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.PushMessage;
import dev.manish.dishpatch.notification.domain.PushSender;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Message;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Result;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Wanted;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends messages through Expo's push service. More than 100 at once go in several calls; when a
 * later call fails, all are sent again and the first phones get theirs twice. One event reaches
 * that many phones only at a location with dozens of people following it.
 */
class ExpoPushSender implements PushSender {

  /** A phone that is off gets nothing older: by then the order has moved on. */
  static final Duration TIME_TO_LIVE = Duration.ofHours(1);

  static final int MOST_MESSAGES = 100;
  static final int MOST_RECEIPTS = 1000;

  private static final Logger LOG = LoggerFactory.getLogger(ExpoPushSender.class);
  private static final String GONE = "DeviceNotRegistered";

  private final ExpoPushClient client;

  ExpoPushSender(ExpoPushClient client) {
    this.client = client;
  }

  @Override
  public List<Handover> send(List<PushMessage> messages) {
    List<Handover> handovers = new ArrayList<>(messages.size());
    for (int from = 0; from < messages.size(); from += MOST_MESSAGES) {
      List<Message> batch =
          messages.subList(from, Math.min(from + MOST_MESSAGES, messages.size())).stream()
              .map(ExpoPushSender::message)
              .toList();
      List<Result> tickets = client.send(batch).data();
      if (tickets.size() != batch.size()) {
        throw new IllegalStateException(
            "Expo answered %d tickets to %d messages".formatted(tickets.size(), batch.size()));
      }
      tickets.forEach(ticket ->
          handovers.add(
              new Handover(
                  Optional.ofNullable(ticket.id()).filter(id -> ticket.isOk()),
                  isGone(ticket, "refused"))));
    }
    return handovers;
  }

  @Override
  public Set<String> deadAmong(Collection<String> receipts) {
    List<String> ids = List.copyOf(receipts);
    Set<String> dead = new HashSet<>();
    for (int from = 0; from < ids.size(); from += MOST_RECEIPTS) {
      client
          .receipts(new Wanted(ids.subList(from, Math.min(from + MOST_RECEIPTS, ids.size()))))
          .data()
          .forEach((id, receipt) -> {
            if (isGone(receipt, "not delivered")) {
              dead.add(id);
            }
          });
    }
    return dead;
  }

  /** Any other error is ours to fix, such as credentials that ran out, so it is logged. */
  private static boolean isGone(Result result, String outcome) {
    if (result.isOk()) {
      return false;
    }
    if (GONE.equals(result.error())) {
      return true;
    }
    LOG.error("A push message was {}: {}", outcome, result.error());
    return false;
  }

  private static Message message(PushMessage message) {
    return new Message(
        message.pushToken(),
        message.title(),
        message.body(),
        message.data(),
        message.sound().map("%s.wav"::formatted).orElse("default"),
        message.sound().orElse(null),
        "high",
        TIME_TO_LIVE.toSeconds());
  }
}
