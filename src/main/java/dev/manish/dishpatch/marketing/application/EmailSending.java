package dev.manish.dishpatch.marketing.application;

import dev.manish.dishpatch.coupon.PersonalCoupons;
import dev.manish.dishpatch.coupon.PersonalCoupons.PersonalCode;
import dev.manish.dishpatch.coupon.PersonalCoupons.PersonalOffer;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail;
import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend;
import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend.GivenCode;
import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend.Status;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.marketing.domain.EmailOffer;
import dev.manish.dishpatch.marketing.infrastructure.AutomaticEmailRepository;
import dev.manish.dishpatch.marketing.infrastructure.AutomaticEmailSendRepository;
import dev.manish.dishpatch.marketing.infrastructure.OfferGuests;
import dev.manish.dishpatch.notification.OfferEmails;
import dev.manish.dishpatch.notification.OfferEmails.Gift;
import dev.manish.dishpatch.notification.OfferEmails.Offer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Sends one planned email (KAN-515). Right before it goes out it looks again: an email that was
 * switched off, a guest who stopped the offers and a win-back to somebody who just ordered are
 * dropped. The code is kept with the send before the mail server is asked, so a second try sends
 * the same one. The mail server is asked outside any transaction.
 */
@Service
class EmailSending {

  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.US);

  private final AutomaticEmailRepository emails;
  private final AutomaticEmailSendRepository sends;
  private final OfferGuests guests;
  private final PersonalCoupons coupons;
  private final OfferWords words;
  private final LocationProfiles locations;
  private final OfferEmails offers;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param emails reads what the owner set up
   * @param sends reads and saves the send
   * @param guests tells whether a guest ordered again
   * @param coupons makes the guest's code
   * @param words says what the email gives
   * @param locations the location's time zone
   * @param offers sends the email
   * @param transactions keeps the code before the email, and the result after it
   * @param clock the time
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  EmailSending(
      AutomaticEmailRepository emails,
      AutomaticEmailSendRepository sends,
      OfferGuests guests,
      PersonalCoupons coupons,
      OfferWords words,
      LocationProfiles locations,
      OfferEmails offers,
      TransactionOperations transactions,
      Clock clock) {
    this.emails = emails;
    this.sends = sends;
    this.guests = guests;
    this.coupons = coupons;
    this.words = words;
    this.locations = locations;
    this.offers = offers;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Sends a planned email once. One that went out or was dropped stays as it is.
   *
   * @param sendId the planned email
   */
  void send(UUID sendId) {
    Optional<Letter> letter = inTransaction(() -> prepare(sendId));
    letter.ifPresent(ready -> {
      boolean went = offers.send(ready.to(), ready.offer());
      inTransaction(() ->
          sends
              .findById(sendId)
              .map(send -> {
                if (went) {
                  send.sent(clock.instant());
                } else {
                  send.drop();
                }
                return sends.save(send);
              }));
    });
  }

  /**
   * Reminds a guest of a code that ends soon, unless they used it or stopped the offers.
   *
   * @param sendId the email that brought the code
   */
  void remind(UUID sendId) {
    Optional<Letter> letter = inTransaction(() -> reminder(sendId));
    letter
        .filter(ready -> offers.send(ready.to(), ready.offer()))
        .ifPresent(ready ->
            inTransaction(() ->
                sends
                    .findById(sendId)
                    .map(send -> {
                      send.reminded(clock.instant());
                      return sends.save(send);
                    })));
  }

  private Optional<Letter> prepare(UUID sendId) {
    Optional<AutomaticEmailSend> planned =
        sends.findById(sendId).filter(send -> send.getStatus() == Status.PLANNED);
    if (planned.isEmpty()) {
      return Optional.empty();
    }
    AutomaticEmailSend send = planned.get();
    Optional<AutomaticEmail> email = enabled(send);
    if (email.isEmpty() || !offers.wanted(send.getEmail()) || !stillDue(send)) {
      send.drop();
      sends.save(send);
      return Optional.empty();
    }
    EmailOffer offer = email.get().terms().offer();
    if (offer.type() != EmailOffer.Type.NONE && send.gift().isEmpty()) {
      Optional<String> title = words.gift(offer, send.getLocationId());
      if (title.isEmpty()) {
        // The free dish left the menu. The owner sees that in the admin.
        send.drop();
        sends.save(send);
        return Optional.empty();
      }
      send.give(code(email.get(), send, title.get()));
      sends.save(send);
    }
    return Optional.of(letter(send, email.get().getSubject(), email.get().getMessage()));
  }

  private Optional<Letter> reminder(UUID sendId) {
    return sends
        .findById(sendId)
        .filter(send -> send.getStatus() == Status.SENT && send.getRemindedAt().isEmpty())
        .filter(send -> enabled(send).filter(AutomaticEmail::isRemind).isPresent())
        .flatMap(send ->
            send.gift()
                .filter(gift -> gift.ends().isAfter(clock.instant()))
                .filter(gift -> !guests.isUsed(gift.couponId()))
                .map(gift -> {
                  String last = DAY.format(gift.ends().atZone(zone(send)));
                  return letter(
                      send,
                      "Your offer ends on %s".formatted(last),
                      "You still have something from us. It ends on %s, so here is your code again."
                          .formatted(last));
                }));
  }

  private GivenCode code(AutomaticEmail email, AutomaticEmailSend send, String title) {
    Instant now = clock.instant();
    ZoneId zone = zone(send);
    LocalDate today = LocalDate.ofInstant(now, zone);
    LocalDate last = send.getBirthday().orElse(today).plusDays(email.terms().validDays());
    Instant ends = OfferDays.endOf(last, zone);
    PersonalCode made =
        coupons.give(
            new PersonalOffer(
                send.getEmail(),
                "Automatic email: %s".formatted(send.getKind().name()),
                gift(email.terms().offer()),
                Optional.ofNullable(email.terms().minimumOrder()),
                now,
                ends));
    return new GivenCode(
        made.couponId(),
        made.code(),
        title,
        words.rule(email.terms(), send.getLocationId()).orElse(null),
        ends);
  }

  private static PersonalCoupons.Gift gift(EmailOffer offer) {
    return switch (offer.type()) {
      case PERCENT_OFF -> new PersonalCoupons.Gift.PercentOff(offer.percentOff());
      case AMOUNT_OFF -> new PersonalCoupons.Gift.AmountOff(offer.amountOff());
      case FREE_DISH -> new PersonalCoupons.Gift.FreeDish(offer.freeItemId());
      case NONE -> throw new IllegalArgumentException("An email without an offer has no code");
    };
  }

  private Optional<AutomaticEmail> enabled(AutomaticEmailSend send) {
    return emails.findByKind(send.getKind()).filter(AutomaticEmail::isEnabled);
  }

  /** A win-back is over once the guest ordered again, or their last order came to nothing. */
  private boolean stillDue(AutomaticEmailSend send) {
    return send.getKind() != EmailKind.WIN_BACK
        || guests.isLastOrder(send.getEmail(), send.getOccasion());
  }

  private ZoneId zone(AutomaticEmailSend send) {
    return locations
        .find(send.getLocationId())
        .map(LocationProfiles.LocationProfile::timeZone)
        .orElseThrow();
  }

  private static Letter letter(AutomaticEmailSend send, String subject, String message) {
    return new Letter(
        send.getEmail(),
        new Offer(
            send.getLocationId(),
            subject,
            message,
            send.gift()
                .map(gift ->
                    new Gift(
                        gift.offer(), Optional.ofNullable(gift.rule()), gift.code(), gift.ends()))
                .orElse(null)));
  }

  private <T> Optional<T> inTransaction(Supplier<Optional<T>> work) {
    return Objects.requireNonNull(transactions.execute(status -> work.get()));
  }

  /**
   * An email that is ready.
   *
   * @param to the guest's address
   * @param offer what it says
   */
  private record Letter(String to, Offer offer) {}
}
