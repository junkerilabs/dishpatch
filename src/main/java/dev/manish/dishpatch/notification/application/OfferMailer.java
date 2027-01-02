package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.Address;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.OfferEmails;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds and sends the restaurant's offers (KAN-515). Each one says that it is an advertisement,
 * names the restaurant with its postal address, and has a link that stops them for good, as the
 * FTC's CAN-SPAM guide asks, next to the one-press stop that Gmail and Yahoo show.
 */
@Service
class OfferMailer implements OfferEmails {

  /** Nobody gets a preview, so its address is one that can't exist. */
  private static final String NOBODY = "guest@example.invalid";

  private static final String STOP_PAGE = "/offers/stop";
  private static final String MENU_PAGE = "/menu";

  private final OfferConsents consents;
  private final CustomerContacts customers;
  private final LocationProfiles locations;
  private final OrderEmailSettings settings;
  private final OrderEmailProperties properties;
  private final StorefrontLinks links;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param consents knows who wants offers, and makes the links that stop them
   * @param customers names a guest who has an account
   * @param locations the location's address, phone and time zone
   * @param settings says where replies go
   * @param properties names the web app's site
   * @param links points each link at the restaurant's own domain
   * @param mailer sends the emails
   */
  OfferMailer(
      OfferConsents consents,
      CustomerContacts customers,
      LocationProfiles locations,
      OrderEmailSettings settings,
      OrderEmailProperties properties,
      StorefrontLinks links,
      Mailer mailer) {
    this.consents = consents;
    this.customers = customers;
    this.locations = locations;
    this.settings = settings;
    this.properties = properties;
    this.links = links;
    this.mailer = mailer;
  }

  @Override
  public boolean wanted(String to) {
    return consents.wants(to);
  }

  @Override
  public boolean send(String to, Offer offer) {
    LocationProfile at = location(offer);
    if (!at.sendsOrderEmails() || !consents.wants(to)) {
      return false;
    }
    String token = consents.newStopLink(to);
    String name =
        customers
            .accountOf(to)
            .flatMap(customers::find)
            .map(CustomerContacts.Contact::name)
            .orElse("");
    // The site carries the code on to checkout, so nobody has to type it.
    URI menuPage =
        page(MENU_PAGE, "coupon", Optional.ofNullable(offer.gift()).map(Gift::code).orElse(null));
    mailer.send(
        message(to, name, offer, at, menuPage, page(STOP_PAGE, "token", token))
            .stoppedBy(page("/api/v1/offer-emails/links/%s/stop".formatted(token), "token", null)));
    return true;
  }

  @Override
  public void sendTest(String to, Offer offer) {
    mailer.send(
        message(
            to,
            "",
            offer,
            location(offer),
            page(MENU_PAGE, "coupon", null),
            page(STOP_PAGE, "token", null)));
  }

  @Override
  public Preview preview(Offer offer) {
    Mailer.Rendered rendered =
        mailer.render(
            message(
                NOBODY,
                "",
                offer,
                location(offer),
                page(MENU_PAGE, "coupon", null),
                page(STOP_PAGE, "token", null)));
    return new Preview(rendered.from(), offer.subject(), rendered.html(), rendered.text());
  }

  @Override
  public long readers() {
    return consents.readers();
  }

  private MailMessage message(
      String to, String name, Offer offer, LocationProfile at, URI menuPage, URI stopPage) {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("name", name);
    variables.put("subject", offer.subject());
    variables.put("message", offer.message());
    variables.put("menuLink", menuPage.toString());
    variables.put("stopLink", stopPage.toString());
    variables.put("address", onOneLine(at.address()));
    Gift gift = offer.gift();
    if (gift != null) {
      variables.put("gift", gift.title());
      variables.put("rule", gift.rule().orElse(""));
      variables.put("code", gift.code());
      variables.put(
          "ends",
          DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
              .withLocale(Locale.US)
              .format(gift.ends().atZone(at.timeZone())));
    }
    return MailMessage.toGuest(
        to,
        offer.subject(),
        "offer",
        variables,
        settings.forLocation(at.id()).replyTo().orElse(null));
  }

  private LocationProfile location(Offer offer) {
    return locations
        .find(offer.locationId())
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  /** A page of the restaurant's own site, with one value in its address when there is one. */
  private URI page(String path, String name, String value) {
    UriComponentsBuilder page =
        UriComponentsBuilder.fromUri(links.page(properties.guestOrderUrl()))
            .replacePath(path)
            .replaceQuery(null);
    Optional.ofNullable(value).ifPresent(given -> page.queryParam(name, given));
    return page.build().toUri();
  }

  private static String onOneLine(Address address) {
    return Stream.of(
            address.line1(),
            address.line2(),
            address.city(),
            "%s %s".formatted(address.region(), address.postalCode()))
        .filter(part -> !part.isBlank())
        .collect(Collectors.joining(", "));
  }
}
