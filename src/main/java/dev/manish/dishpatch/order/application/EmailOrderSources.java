package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.EmailOrderComparison;
import dev.manish.dishpatch.order.domain.EmailOrderComparison.Entry;
import dev.manish.dishpatch.order.domain.EmailOrderSource;
import dev.manish.dishpatch.order.domain.EmailOrderSource.Mode;
import dev.manish.dishpatch.order.infrastructure.EmailOrderSourceRepository;
import dev.manish.dishpatch.order.infrastructure.EmailedOrderRows;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether the orders that reach a location by email come in, for each place they come from
 * (KAN-444). The program that reads them asks before each round, and none of its new orders is
 * taken from a place that isn't live, so turning one back works at once even if the program lags.
 */
@Service
public class EmailOrderSources {

  /** The places, in the order they are shown. */
  public static final List<OrderChannel> CHANNELS =
      List.of(OrderChannel.OTHER_WEBSITE, OrderChannel.GRUBHUB, OrderChannel.DOORDASH);

  /** An order's time may differ a little between its email and the program that sent it in. */
  private static final Duration AROUND = Duration.ofDays(1);

  private static final int MOST_ORDERS = 10_000;

  private final EmailOrderSourceRepository sources;
  private final EmailedOrderRows orders;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param sources the places that were changed
   * @param orders the orders that came from them
   * @param events publishes the audit events
   * @param clock when they change
   */
  EmailOrderSources(
      EmailOrderSourceRepository sources,
      EmailedOrderRows orders,
      ApplicationEventPublisher events,
      Clock clock) {
    this.sources = sources;
    this.orders = orders;
    this.events = events;
    this.clock = clock;
  }

  /**
   * What happens to a location's order emails.
   *
   * @param locationId the location
   * @return every place, off where nobody chose
   */
  @Transactional(readOnly = true)
  public Settings at(UUID locationId) {
    return Settings.of(sources.findByLocationId(locationId));
  }

  /**
   * Changes it.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param wanted the mode of each place; one left out stays as it is
   * @return every place as it is now
   * @throws DomainException when the person doesn't work at the location, or the settings changed
   *     since they were read
   */
  @Transactional
  public Settings change(
      StaffMember staff, UUID locationId, IfMatch precondition, Map<OrderChannel, Mode> wanted) {
    staff.requireWorksAt(locationId);
    List<EmailOrderSource> stored = sources.findByLocationId(locationId);
    precondition.check(Settings.of(stored).version());
    Map<OrderChannel, EmailOrderSource> known =
        stored.stream()
            .collect(Collectors.toMap(EmailOrderSource::getChannel, Function.identity()));
    Instant now = clock.instant();
    List<String> changes = new ArrayList<>();
    for (OrderChannel channel : CHANNELS) {
      EmailOrderSource source =
          Optional.ofNullable(known.get(channel))
              .orElseGet(() -> new EmailOrderSource(locationId, channel, now));
      Mode before = source.getMode();
      Mode mode = wanted.getOrDefault(channel, before);
      if (mode != before) {
        source.change(mode, now);
        UniqueConstraints.save(
            () -> sources.saveAndFlush(source),
            "uq_email_order_sources_tenant_id_location_id_channel",
            EmailOrderSources::changedMeanwhile);
        changes.add("%s %s to %s".formatted(channel, before, mode));
      }
    }
    if (!changes.isEmpty()) {
      events.publishEvent(
          new AuditEvent(
                  "EMAIL_ORDER_SOURCES_CHANGED",
                  AuditEvent.Outcome.SUCCESS,
                  staff.userId(),
                  "location",
                  locationId.toString())
              .withDetail(String.join(", ", changes)));
    }
    return at(locationId);
  }

  /**
   * Holds the orders that were read in emails beside those that are here, whoever sent them in.
   *
   * @param locationId the location
   * @param channels the places whose emails were read
   * @param from orders placed from then on count
   * @param to and only those placed before then
   * @param emailed what the emails say
   * @return what doesn't match
   */
  @Transactional(readOnly = true)
  public EmailOrderComparison compare(
      UUID locationId, Set<OrderChannel> channels, Instant from, Instant to, List<Entry> emailed) {
    return EmailOrderComparison.of(
        from,
        to,
        emailed,
        orders.placed(locationId, channels, from.minus(AROUND), to.plus(AROUND), MOST_ORDERS));
  }

  /**
   * Refuses a new order from a place whose orders don't come in.
   *
   * @param locationId the location
   * @param channel the place
   * @throws DomainException with {@link OrderErrorCode#EMAIL_SOURCE_NOT_LIVE}
   */
  void requireLive(UUID locationId, OrderChannel channel) {
    if (at(locationId).sources().get(channel).mode() != Mode.LIVE) {
      throw new DomainException(
          OrderErrorCode.EMAIL_SOURCE_NOT_LIVE,
          "The restaurant doesn't take %s orders by email now".formatted(channel));
    }
  }

  private static DomainException changedMeanwhile() {
    return new DomainException(
        PlatformErrorCode.STALE_VERSION,
        "Another request changed these settings. Read them again.");
  }

  /**
   * What happens to a location's order emails.
   *
   * @param sources every place
   * @param version the version that {@code If-Match} checks
   */
  public record Settings(Map<OrderChannel, Source> sources, long version) {

    // No row is ever deleted and each change adds one to its row, so the sum only grows.
    private static Settings of(List<EmailOrderSource> stored) {
      Map<OrderChannel, Source> all = new EnumMap<>(OrderChannel.class);
      CHANNELS.forEach(channel -> all.put(channel, new Source(Mode.OFF, Optional.empty())));
      stored.forEach(
          one -> all.put(one.getChannel(), new Source(one.getMode(), Optional.of(one.getSince()))));
      return new Settings(all, stored.stream().mapToLong(one -> one.getVersion() + 1).sum());
    }
  }

  /**
   * One place that order emails come from.
   *
   * @param mode what happens to them
   * @param since since when; empty when nobody ever chose
   */
  public record Source(Mode mode, Optional<Instant> since) {}
}
