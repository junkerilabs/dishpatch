package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Emails a guest about their reservation (KAN-303, KAN-305), with the time on the location's clock
 * and a private link to see or cancel the booking, and tells the location of online bookings and
 * cancellations.
 */
@Service
public class ReservationMailer {

  /**
   * The web app page that opens a reservation by its link, beside the guest order page on the same
   * site, so it needs no setting of its own.
   */
  static final String PAGE = "/reservations";

  private final Reservations reservations;
  private final LocationProfiles locations;
  private final OrderEmailSettings settings;
  private final OrderEmailProperties properties;
  private final StorefrontLinks links;
  private final LocationInbox inbox;
  private final Mailer mailer;
  private final TransactionTemplate transactions;

  /**
   * Creates the mailer.
   *
   * @param reservations reads the reservation and issues its links
   * @param locations reads the location's name, address and time zone
   * @param settings the location's reply-to address
   * @param properties names the web app's site
   * @param links points the link at the restaurant's own domain
   * @param inbox where the location's own notices go
   * @param mailer renders and sends the email
   * @param transactions reads and issues the link before the email is sent
   */
  ReservationMailer(
      Reservations reservations,
      LocationProfiles locations,
      OrderEmailSettings settings,
      OrderEmailProperties properties,
      StorefrontLinks links,
      LocationInbox inbox,
      Mailer mailer,
      TransactionTemplate transactions) {
    this.reservations = reservations;
    this.locations = locations;
    this.settings = settings;
    this.properties = properties;
    this.links = links;
    this.inbox = inbox;
    this.mailer = mailer;
    this.transactions = transactions;
  }

  /**
   * Sends the email of one task in the bound tenant. Nothing is sent when the reservation has moved
   * on since: cancelled before its confirmation went out, or moved to another day than the one a
   * reminder is for.
   *
   * @param task the reservation and what the email says
   */
  public void send(ReservationEmailTask task) {
    // The email goes out after the transaction commits, so a slow mail server holds no connection.
    // TransactionTemplate.execute is declared nullable; prepare never returns null.
    Objects.requireNonNullElse(
            transactions.execute(status -> prepare(task)), Optional.<MailMessage>empty())
        .ifPresent(mailer::send);
  }

  private Optional<MailMessage> prepare(ReservationEmailTask task) {
    ReservationEmail email = task.email();
    Optional<ReservationView> found =
        reservations
            .find(task.reservationId())
            .filter(reservation -> email.fits(reservation.status()))
            .filter(reservation ->
                email != ReservationEmail.REMINDER
                    || reservation.startsAt().equals(task.startsAt()));
    Optional<LocationProfile> location =
        found.flatMap(reservation -> locations.find(reservation.locationId()));
    if (location.isEmpty()) {
      return Optional.empty();
    }
    return email.isToLocation()
        ? toLocation(email, found.get(), location.get())
        : toGuest(email, found.get(), location.get());
  }

  private Optional<MailMessage> toGuest(
      ReservationEmail email, ReservationView reservation, LocationProfile at) {
    return reservation
        .guest()
        .email()
        .map(address -> {
          Map<String, Object> variables = variables(email, reservation, at);
          variables.put("locationPhone", at.phone());
          variables.put("address", "%s, %s".formatted(at.address().line1(), at.address().city()));
          if (email != ReservationEmail.CANCELLED) {
            variables.put("link", link(reservation.id()));
          }
          return MailMessage.toGuest(
              address,
              email.subject(at.name()),
              "reservation",
              variables,
              settings.forLocation(at.id()).replyTo().orElse(null));
        });
  }

  private Optional<MailMessage> toLocation(
      ReservationEmail email, ReservationView reservation, LocationProfile at) {
    return inbox
        .of(at.id())
        .map(address -> {
          Map<String, Object> variables = variables(email, reservation, at);
          variables.put("name", reservation.guest().name());
          variables.put("phone", reservation.guest().phone());
          variables.put("note", reservation.guest().note());
          return MailMessage.toTeam(
              address,
              email.subject(at.name()),
              "reservation-notice",
              variables,
              reservation.guest().email().orElse(null));
        });
  }

  private static Map<String, Object> variables(
      ReservationEmail email, ReservationView reservation, LocationProfile at) {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("update", email.name());
    variables.put("locationName", at.name());
    variables.put("partySize", reservation.partySize());
    variables.put("startsAt", EmailTimes.format(reservation.startsAt(), at.timeZone()));
    return variables;
  }

  private String link(UUID reservationId) {
    URI page = links.page(properties.guestOrderUrl().resolve(PAGE));
    return UriComponentsBuilder.fromUri(page)
        .queryParam("token", reservations.issueLink(reservationId))
        .build()
        .toUriString();
  }
}
