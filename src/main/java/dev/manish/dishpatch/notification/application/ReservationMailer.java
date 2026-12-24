package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationStatus;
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
 * Emails a guest about their reservation (KAN-303), with the time on the location's clock and a
 * private link to see or cancel the booking.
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
   * @param mailer renders and sends the email
   * @param transactions reads and issues the link before the email is sent
   */
  ReservationMailer(
      Reservations reservations,
      LocationProfiles locations,
      OrderEmailSettings settings,
      OrderEmailProperties properties,
      StorefrontLinks links,
      Mailer mailer,
      TransactionTemplate transactions) {
    this.reservations = reservations;
    this.locations = locations;
    this.settings = settings;
    this.properties = properties;
    this.links = links;
    this.mailer = mailer;
    this.transactions = transactions;
  }

  /**
   * Sends an email about a reservation in the bound tenant. A confirmation that waited until after
   * the booking was cancelled is not sent.
   *
   * @param reservationId the reservation
   * @param email what it says
   */
  public void send(UUID reservationId, ReservationEmail email) {
    // The email goes out after the transaction commits, so a slow mail server holds no connection.
    // TransactionTemplate.execute is declared nullable; prepare never returns null.
    Objects.requireNonNullElse(
            transactions.execute(status -> prepare(reservationId, email)),
            Optional.<MailMessage>empty())
        .ifPresent(mailer::send);
  }

  private Optional<MailMessage> prepare(UUID reservationId, ReservationEmail email) {
    Optional<ReservationView> found =
        reservations
            .find(reservationId)
            .filter(reservation -> reservation.status() == ReservationStatus.BOOKED);
    Optional<LocationProfile> location =
        found.flatMap(reservation -> locations.find(reservation.locationId()));
    if (location.isEmpty()) {
      return Optional.empty();
    }
    ReservationView reservation = found.get();
    LocationProfile at = location.get();
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("update", email.name());
    variables.put("name", reservation.guest().name());
    variables.put("locationName", at.name());
    variables.put("locationPhone", at.phone());
    variables.put("address", "%s, %s".formatted(at.address().line1(), at.address().city()));
    variables.put("partySize", reservation.partySize());
    variables.put("startsAt", EmailTimes.format(reservation.startsAt(), at.timeZone()));
    variables.put("link", link(reservationId));
    return Optional.of(
        new MailMessage(
            reservation.guest().email(),
            "Your table at %s is booked".formatted(at.name()),
            "reservation",
            variables,
            settings.forLocation(at.id()).replyTo().orElse(null)));
  }

  private String link(UUID reservationId) {
    URI page = links.page(properties.guestOrderUrl().resolve(PAGE));
    return UriComponentsBuilder.fromUri(page)
        .queryParam("token", reservations.issueLink(reservationId))
        .build()
        .toUriString();
  }
}
