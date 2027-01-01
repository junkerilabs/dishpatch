package dev.manish.dishpatch.order.application;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.Caller;
import dev.manish.dishpatch.order.domain.PhoneCall;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.PhoneCallRows;
import dev.manish.dishpatch.order.infrastructure.PhoneCallRows.CallSearch;
import dev.manish.dishpatch.order.infrastructure.PhoneCallRows.CallerPattern;
import dev.manish.dishpatch.order.infrastructure.PhoneCallRows.Heard;
import dev.manish.dishpatch.order.infrastructure.PhoneCustomerRows;
import dev.manish.dishpatch.order.infrastructure.PhoneCustomerRows.Ordered;
import dev.manish.dishpatch.order.infrastructure.PhoneCustomerRows.SavedCaller;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who called a location, for its tills. Whatever hears the phone line reports each call with {@link
 * #heard}: which line, whose number and when. It doesn't matter whether that is a box on an
 * internet line, one on an ordinary line, or a phone company's own service.
 */
@Service
public class PhoneCalls {

  /** How long staff are reminded of a caller they missed. */
  static final Duration CALL_BACK_WITHIN = Duration.ofDays(7);

  private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();
  private static final int FAVORITES = 3;
  private static final int RECENT_ORDERS = 5;
  private static final int RECENT_CALLS = 20;

  private final PhoneCallRows calls;
  private final PhoneCustomerRows customers;
  private final CustomerQueries orders;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param calls the calls
   * @param customers what staff wrote down about callers
   * @param orders what callers ordered
   * @param locations a location's country and time zone
   * @param events tells open tills
   * @param clock the current time
   */
  public PhoneCalls(
      PhoneCallRows calls,
      PhoneCustomerRows customers,
      CustomerQueries orders,
      LocationProfiles locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.calls = calls;
    this.customers = customers;
    this.orders = orders;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Whether a location keeps its calls.
   *
   * @param locationId the location
   * @return true once a manager switched it on
   */
  public boolean isOn(UUID locationId) {
    return calls.active(locationId);
  }

  /**
   * Switches caller ID on or off. The calls that were kept stay until they are old.
   *
   * @param locationId the location
   * @param on whether the location keeps its calls
   */
  @Transactional
  public void turn(UUID locationId, boolean on) {
    calls.activate(locationId, on);
  }

  /**
   * Takes in what was heard on a phone line. The same thing heard twice, by two tills or sent
   * again, counts once.
   *
   * @param locationId the location
   * @param heard what was heard
   * @throws DomainException with {@link OrderErrorCode#CALLER_ID_OFF} when the location keeps no
   *     calls
   */
  @Transactional
  public void heard(UUID locationId, LineEvent heard) {
    if (!calls.lockActive(locationId)) {
      throw new DomainException(
          OrderErrorCode.CALLER_ID_OFF, "A manager switches caller ID on for the location");
    }
    Instant now = clock.instant();
    // A till's clock may run ahead, and a call can't have started later.
    Instant at = heard.at().filter(now::isAfter).orElse(now);
    Heard call =
        new Heard(
            locationId,
            heard.line(),
            heard.number().flatMap(number -> phone(number, location(locationId))),
            at);
    Optional<UUID> changed =
        switch (heard.type()) {
          case RINGING ->
              calls.sameRing(call).isPresent()
                  ? Optional.empty()
                  : Optional.of(calls.add(call, heard.name()));
          case ANSWERED -> calls.onLine(call).filter(id -> calls.answered(id, at));
          case ENDED -> calls.onLine(call).filter(id -> calls.ended(id, at));
        };
    changed.ifPresent(id -> {
      if (heard.type() == LineEventType.ANSWERED) {
        calls.settleUpTo(id, now);
      }
      changed(id, locationId, heard.type() == LineEventType.RINGING);
    });
  }

  /**
   * Lists calls, newest first.
   *
   * @param locationId the location
   * @param view which ones
   * @param typed only by callers whose name or number has this; empty for all
   * @param limit the most to return
   * @return the calls, and how many callers wait
   */
  @Transactional(readOnly = true)
  public CallList list(UUID locationId, View view, String typed, int limit) {
    Instant now = clock.instant();
    Instant today = startOfToday(location(locationId));
    Instant waitingSince = now.minus(CALL_BACK_WITHIN);
    CallSearch search =
        new CallSearch(
            view == View.TODAY ? Optional.of(today) : Optional.empty(),
            view == View.EARLIER ? Optional.of(today) : Optional.empty(),
            view == View.MISSED ? Optional.of(waitingSince) : Optional.empty(),
            typed.isBlank() ? Optional.empty() : Optional.of(pattern(typed)));
    List<PhoneCall> found = calls.latest(locationId, search, limit + 1);
    return new CallList(
        found.stream().limit(limit).toList(),
        found.size() > limit,
        calls.waiting(locationId, waitingSince),
        today,
        now);
  }

  /**
   * One call and what the location knows of the caller.
   *
   * @param locationId the location
   * @param callId the call
   * @return the call, with no caller when they hid their number
   * @throws DomainException when the location has no such call
   */
  @Transactional(readOnly = true)
  public OpenedCall open(UUID locationId, UUID callId) {
    PhoneCall call = find(locationId, callId);
    return new OpenedCall(
        call, call.phone().map(phone -> caller(locationId, phone)), clock.instant());
  }

  /**
   * Saves who a caller is, over what was saved before.
   *
   * @param locationId the location
   * @param callId a call of theirs
   * @param name their name
   * @param note what else to know, or empty
   * @throws DomainException when the location has no such call, or with {@link
   *     OrderErrorCode#CALLER_HIDDEN} when they hid their number
   */
  @Transactional
  public void save(UUID locationId, UUID callId, String name, Optional<String> note) {
    String phone =
        find(locationId, callId)
            .phone()
            .orElseThrow(() ->
                new DomainException(
                    OrderErrorCode.CALLER_HIDDEN, "There is no number to save them under"));
    customers.save(locationId, phone, name, note);
  }

  /**
   * Notes that nobody has to call back any more.
   *
   * @param locationId the location
   * @param callId the missed call
   * @throws DomainException when the location has no such call
   */
  @Transactional
  public void settle(UUID locationId, UUID callId) {
    find(locationId, callId);
    Instant now = clock.instant();
    calls.settle(locationId, callId, now);
    calls.settleUpTo(callId, now);
    changed(callId, locationId, false);
  }

  /**
   * Notes the order that staff took from a call. Whoever called has then been spoken to.
   *
   * @param locationId the location
   * @param callId the call
   * @param orderId the order
   * @throws DomainException when the location has no such call or order
   */
  @Transactional
  public void tookOrder(UUID locationId, UUID callId, UUID orderId) {
    if (!calls.takeOrder(locationId, callId, orderId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such call or order");
    }
    settle(locationId, callId);
  }

  /**
   * What staff wrote down about a customer's phone numbers, for their export.
   *
   * @param email the customer's email, which says which numbers are theirs
   * @return the notes
   */
  List<SavedCaller> notesAbout(String email) {
    List<String> phones = calls.numbersOf(email);
    return phones.isEmpty() ? List.of() : customers.saved(phones);
  }

  /**
   * Deletes the calls from a customer's phone numbers and what staff wrote down about them.
   *
   * @param email the customer's email, which says which numbers are theirs
   */
  void forget(String email) {
    List<String> phones = calls.numbersOf(email);
    if (!phones.isEmpty()) {
      calls.erase(phones);
      customers.erase(phones);
    }
  }

  private Caller caller(UUID locationId, String phone) {
    ZonedDateTime now = clock.instant().atZone(location(locationId).timeZone());
    Ordered ordered = customers.ordered(locationId, phone, Customers.regularSince(now));
    return new Caller(
        customers.note(locationId, phone),
        ordered.orders(),
        ordered.firstOrderAt(),
        ordered.lately() >= Customers.REGULAR_ORDERS,
        orders.favoritesOfPhone(phone, locationId, FAVORITES),
        orders.recentOfPhone(phone, locationId, RECENT_ORDERS),
        calls.from(locationId, phone, RECENT_CALLS));
  }

  private PhoneCall find(UUID locationId, UUID callId) {
    return calls
        .find(locationId, callId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such call"));
  }

  private LocationProfile location(UUID locationId) {
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  private Instant startOfToday(LocationProfile location) {
    return clock.instant().atZone(location.timeZone()).truncatedTo(ChronoUnit.DAYS).toInstant();
  }

  private void changed(UUID callId, UUID locationId, boolean ringing) {
    events.publishEvent(new CallChange(callId, locationId, ringing, clock.instant()));
  }

  private static CallerPattern pattern(String typed) {
    PeopleSearch search = PeopleSearch.atTill(typed);
    return new CallerPattern(search.pattern(), search.phonePattern());
  }

  /**
   * The number in E.164 form. A line says something else, such as "P", when the caller hides it.
   */
  private static Optional<String> phone(String number, LocationProfile location) {
    try {
      PhoneNumber parsed = PHONE_NUMBERS.parse(number, location.address().countryCode());
      return PHONE_NUMBERS.isValidNumber(parsed)
          ? Optional.of(PHONE_NUMBERS.format(parsed, PhoneNumberFormat.E164))
          : Optional.empty();
    } catch (NumberParseException notNumber) {
      return Optional.empty();
    }
  }

  /** What can be heard on a phone line. */
  public enum LineEventType {
    /** Somebody calls. */
    RINGING,
    /** Somebody picked up. */
    ANSWERED,
    /** The call is over. */
    ENDED
  }

  /** Which calls to list. */
  public enum View {
    /** Since midnight at the location. */
    TODAY,
    /** Those of the last seven days that nobody picked up and nobody settled. */
    MISSED,
    /** Before today. */
    EARLIER
  }

  /**
   * Something heard on a phone line.
   *
   * @param type what
   * @param line which line, for a location with more than one
   * @param number the caller's number as the line says it
   * @param name what the phone company calls them
   * @param at when; empty for now
   */
  public record LineEvent(
      LineEventType type,
      Optional<String> line,
      Optional<String> number,
      Optional<String> name,
      Optional<Instant> at) {

    /** Leaves the caller out of logs. */
    @Override
    public String toString() {
      return "LineEvent[type=%s]".formatted(type);
    }
  }

  /**
   * Some of a location's calls.
   *
   * @param calls the calls, newest first
   * @param more whether there are older ones
   * @param waiting how many missed calls of the last seven days nobody settled
   * @param today when today began at the location
   * @param now the time
   */
  public record CallList(
      List<PhoneCall> calls, boolean more, int waiting, Instant today, Instant now) {

    /** Copies the list. */
    public CallList {
      calls = List.copyOf(calls);
    }
  }

  /**
   * One call with who made it.
   *
   * @param call the call
   * @param caller what the location knows of them; empty when they hid their number
   * @param now the time
   */
  public record OpenedCall(PhoneCall call, Optional<Caller> caller, Instant now) {}
}
