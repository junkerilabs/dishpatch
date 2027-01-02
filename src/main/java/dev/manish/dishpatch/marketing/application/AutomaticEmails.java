package dev.manish.dishpatch.marketing.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail.EmailDraft;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.marketing.domain.EmailOffer;
import dev.manish.dishpatch.marketing.domain.EmailResult;
import dev.manish.dishpatch.marketing.domain.MarketingErrorCode;
import dev.manish.dishpatch.marketing.infrastructure.AutomaticEmailRepository;
import dev.manish.dishpatch.marketing.infrastructure.EmailResults;
import dev.manish.dishpatch.marketing.infrastructure.OpenLocations;
import dev.manish.dishpatch.notification.OfferEmails;
import dev.manish.dishpatch.notification.OfferEmails.Gift;
import dev.manish.dishpatch.notification.OfferEmails.Offer;
import dev.manish.dishpatch.notification.OfferEmails.Preview;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The emails a restaurant sends by itself, as its owner sees and changes them (KAN-515): one for
 * each {@link EmailKind}, off until the owner switches it on.
 */
@Service
public class AutomaticEmails {

  /** Stands for a guest's own code in a preview and a test. No coupon ever has it. */
  static final String SAMPLE_CODE = "YOURCODE";

  private final AutomaticEmailRepository emails;
  private final EmailResults results;
  private final OpenLocations open;
  private final LocationProfiles locations;
  private final OfferWords words;
  private final OfferEmails offers;
  private final OwnerContacts owners;
  private final RestaurantNames restaurants;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param emails reads and saves the emails
   * @param results adds up what they brought in
   * @param open the restaurant's open locations
   * @param locations their addresses and clocks
   * @param words says what an email gives
   * @param offers builds and sends the emails
   * @param owners the owner's address, for a test
   * @param restaurants names the restaurant
   * @param events publishes audit events
   * @param clock when an email is switched on
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  AutomaticEmails(
      AutomaticEmailRepository emails,
      EmailResults results,
      OpenLocations open,
      LocationProfiles locations,
      OfferWords words,
      OfferEmails offers,
      OwnerContacts owners,
      RestaurantNames restaurants,
      ApplicationEventPublisher events,
      Clock clock) {
    this.emails = emails;
    this.results = results;
    this.open = open;
    this.locations = locations;
    this.words = words;
    this.offers = offers;
    this.owners = owners;
    this.restaurants = restaurants;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Every email with its results, and who can get them.
   *
   * @return the overview
   */
  @Transactional(readOnly = true)
  public Overview overview() {
    Map<EmailKind, AutomaticEmail> stored =
        emails.findAll().stream()
            .collect(Collectors.toMap(AutomaticEmail::getKind, Function.identity()));
    Map<EmailKind, EmailResult> all = results.all();
    String restaurant = restaurants.currentName();
    List<LocationProfile> profiles =
        open.oldestFirst().stream().map(locations::find).flatMap(Optional::stream).toList();
    return new Overview(
        offers.readers(),
        !profiles.isEmpty() && profiles.stream().noneMatch(LocationProfile::sendsOrderEmails),
        Arrays.stream(EmailKind.values())
            .map(kind ->
                view(
                    Optional.ofNullable(stored.get(kind))
                        .orElseGet(() -> new AutomaticEmail(kind, restaurant)),
                    stored.containsKey(kind),
                    all.getOrDefault(kind, EmailResult.NONE)))
            .toList());
  }

  /**
   * Changes an email.
   *
   * @param kind which
   * @param precondition the version the owner last read
   * @param draft the email as it should be
   * @return the email now
   * @throws DomainException with a {@link MarketingErrorCode}, or a precondition code
   */
  @Transactional
  public EmailView change(EmailKind kind, IfMatch precondition, EmailDraft draft) {
    Optional<AutomaticEmail> stored = emails.findByKind(kind);
    precondition.check(stored.map(email -> email.getVersion() + 1).orElse(0L));
    requireDish(draft.terms().offer());
    AutomaticEmail email =
        stored.orElseGet(() -> new AutomaticEmail(kind, restaurants.currentName()));
    final boolean before = email.isEnabled();
    email.change(draft, clock.instant());
    AutomaticEmail saved =
        UniqueConstraints.save(
            () -> emails.saveAndFlush(email),
            "uq_automatic_emails_tenant_id_kind",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed this email. Read it again."));
    String action =
        before == saved.isEnabled()
            ? "AUTOMATIC_EMAIL_CHANGED"
            : saved.isEnabled() ? "AUTOMATIC_EMAIL_SWITCHED_ON" : "AUTOMATIC_EMAIL_SWITCHED_OFF";
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, "automatic_email", kind.name()));
    return view(saved, true, results.all().getOrDefault(kind, EmailResult.NONE));
  }

  /**
   * An email as a guest would get it, before it is saved.
   *
   * @param kind which
   * @param draft the email as the owner has it on the screen
   * @return the email
   */
  @Transactional(readOnly = true)
  public Preview preview(EmailKind kind, EmailDraft draft) {
    return offers.preview(sample(kind, draft));
  }

  /**
   * Sends an email to the owner who asks for it, as a guest would get it. It waits for the mail
   * server, so it runs in no transaction.
   *
   * @param kind which
   * @param draft the email as the owner has it on the screen
   * @param ownerId the signed-in owner
   * @return the address it went to
   */
  public String test(EmailKind kind, EmailDraft draft, UUID ownerId) {
    String to =
        owners
            .activeOwner(ownerId)
            .map(OwnerContacts.OwnerContact::email)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such owner"));
    offers.sendTest(to, sample(kind, draft));
    return to;
  }

  /**
   * The birthday treat that guests can look forward to.
   *
   * @return what it is, or empty while the birthday email is off
   */
  @Transactional(readOnly = true)
  public Optional<String> birthdayTreat() {
    return emails
        .findByKind(EmailKind.BIRTHDAY)
        .filter(AutomaticEmail::isEnabled)
        .flatMap(email ->
            open.oldestFirst().stream()
                .findFirst()
                .flatMap(at -> words.gift(email.terms().offer(), at)));
  }

  private Offer sample(EmailKind kind, EmailDraft draft) {
    UUID at =
        open.oldestFirst().stream()
            .findFirst()
            .orElseThrow(() ->
                new DomainException(
                    MarketingErrorCode.AUTOMATIC_EMAIL_NEEDS_LOCATION,
                    "Open a location first: every offer shows its postal address."));
    LocationProfile profile = locations.find(at).orElseThrow();
    LocalDate today = LocalDate.now(clock.withZone(profile.timeZone()));
    LocalDate last =
        today.plusDays(
            draft.terms().validDays()
                + (kind == EmailKind.BIRTHDAY ? draft.terms().afterCount() : 0L));
    return new Offer(
        at,
        draft.subject().strip(),
        draft.message().strip(),
        words
            .gift(draft.terms().offer(), at)
            .map(title ->
                new Gift(
                    title,
                    words.rule(draft.terms(), at),
                    SAMPLE_CODE,
                    OfferDays.endOf(last, profile.timeZone())))
            .orElse(null));
  }

  private void requireDish(EmailOffer offer) {
    if (offer.freeItemId() != null
        && open.oldestFirst().stream()
            .findFirst()
            .flatMap(at -> words.dish(offer.freeItemId(), at))
            .isEmpty()) {
      throw new DomainException(
          MarketingErrorCode.AUTOMATIC_EMAIL_DISH_NOT_FOUND,
          "Pick a dish that guests can order now.");
    }
  }

  private EmailView view(AutomaticEmail email, boolean stored, EmailResult result) {
    EmailOffer offer = email.terms().offer();
    boolean dishGone =
        offer.freeItemId() != null
            && open.oldestFirst().stream()
                .findFirst()
                .flatMap(at -> words.dish(offer.freeItemId(), at))
                .isEmpty();
    return new EmailView(email, stored ? email.getVersion() + 1 : 0, dishGone, result);
  }

  /**
   * The emails of a restaurant.
   *
   * @param readers how many guests want offers
   * @param guestEmailsOff whether every open location has its emails to guests switched off, which
   *     stops these too
   * @param emails every email, one a kind
   */
  public record Overview(long readers, boolean guestEmailsOff, List<EmailView> emails) {

    /** Copies the list. */
    public Overview {
      emails = List.copyOf(emails);
    }
  }

  /**
   * One email as its owner sees it.
   *
   * @param email the email
   * @param version the version, for a conditional change; 0 while it was never changed
   * @param dishGone whether its free dish left the menu, which holds the email back
   * @param result what it brought in
   */
  public record EmailView(
      AutomaticEmail email, long version, boolean dishGone, EmailResult result) {}
}
