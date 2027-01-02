package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.Scheduler;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.marketing.application.EmailPlanner;
import dev.manish.dishpatch.notification.OfferEmails;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.BackgroundTasks;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * The emails a restaurant sends by itself (KAN-515 to KAN-518), from the owner's settings over the
 * morning's run to the guest's code online and at the till. Orders are moved into the past, and the
 * restaurant's clock to its morning, so nothing waits for a real day.
 */
class AutomaticEmailE2eIT extends TillE2eTest {

  private static final String EMAILS = "/api/v1/admin/automatic-emails";
  private static final Pattern CODE = Pattern.compile("Your code: (\\S+)");
  private static final String MISSED = "We miss you";

  @Autowired private EmailPlanner planner;
  @Autowired private Scheduler scheduler;
  @Autowired private OfferEmails offers;

  @BeforeEach
  void takeCash() {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              CheckoutE2eIT.takeCash(locations.findById(location).orElseThrow());
              return null;
            }));
  }

  @Test
  void everyEmail_startsOff_andTheOwnerSetsItUp() {
    JsonNode all = read(owner, EMAILS);
    assertThat(all.get("emails")).hasSize(4);
    assertThat(all.get("readers").asLong()).isZero();
    assertThat(all.get("guestEmailsOff").asBoolean()).isFalse();
    for (JsonNode email : all.get("emails")) {
      assertThat(email.get("enabled").asBoolean()).isFalse();
      assertThat(email.get("version").asLong()).isZero();
      assertThat(email.get("sent").asLong()).isZero();
    }
    refused(
        change("WIN_BACK", 0, with(winBack(), "afterCount", 31)), 422, "AUTOMATIC_EMAIL_INVALID");
    refused(
        change(
            "WIN_BACK",
            0,
            without(without(with(winBack(), "offer", "NONE"), "percentOff"), "minimumOrder")),
        422,
        "AUTOMATIC_EMAIL_NEEDS_OFFER");
    refused(
        change("BIRTHDAY", 0, with(birthday(), "freeItemId", UUID.randomUUID().toString())),
        422,
        "AUTOMATIC_EMAIL_DISH_NOT_FOUND");
    refused(
        change("BIRTHDAY", 0, without(birthday(), "freeItemId")),
        422,
        "AUTOMATIC_EMAIL_NEEDS_OFFER");
    JsonNode on = json(change("WIN_BACK", 0, winBack()).expectStatus().isOk());
    assertThat(on.get("enabledAt").asString()).isNotEmpty();
    assertThat(on.get("version").asLong()).isEqualTo(1);
    refused(change("WIN_BACK", 0, winBack()), 412, "PRECONDITION_FAILED");
    json(change("WIN_BACK", 1, with(winBack(), "enabled", false)).expectStatus().isOk());

    JsonNode preview =
        json(owner.post(EMAILS + "/BIRTHDAY/preview", birthday()).expectStatus().isOk());
    assertThat(preview.get("from").asString()).isEqualTo(tenant.getName());
    assertThat(preview.get("text").asString()).contains("A free Cola", "YOURCODE");
    assertThat(preview.get("html").asString()).contains("A free Cola", "YOURCODE", "Advertisement");
    refused(useCoupon(take(null, newEmail()), "YOURCODE"), 422, "COUPON_NOT_FOUND");
    String sentTo =
        json(owner.post(EMAILS + "/WIN_BACK/test-emails", winBack()).expectStatus().isOk())
            .get("sentTo")
            .asString();
    assertThat(Mailbox.text(mailbox().await(MISSED, sentTo))).contains("15% off your next order");
    manager.get(EMAILS).expectStatus().isForbidden();
  }

  @Test
  void untilTheOwnerSwitchesOneOn_noGuestGetsAnything() {
    String gone = agreed();
    take(30, gone);
    String fresh = agreed();
    take(1, fresh);
    String regular = agreed();
    for (int order = 0; order < 5; order++) {
      take(1, regular);
    }
    String celebrates = agreed();
    born(celebrates, LocalDate.now(morningZone()).plusDays(5), 30);

    morning();
    morning();
    settled();
    for (String guest : List.of(gone, fresh, regular, celebrates)) {
      assertThat(offersTo(guest)).isZero();
    }
    for (String table :
        List.of("automatic_emails", "automatic_email_sends", "automatic_email_runs")) {
      assertThat(rows(table)).as(table).isZero();
    }

    // The same guests are found once an email is on.
    on("WIN_BACK", winBack());
    on("BIRTHDAY", birthday());
    morning();
    mailbox().await(MISSED, gone);
    mailbox().await("Happy birthday", celebrates);
    settled();
    assertThat(offersTo(fresh)).isZero();
    assertThat(offersTo(regular)).isZero();
  }

  @Test
  void winBack_goesOnce_toGuestsWhoAgreed_andItsCodeIsTheirsAlone() {
    on("WIN_BACK", winBack());
    String gone = agreed();
    String silent = newEmail();
    String stopped = agreed();
    String back = agreed();
    for (String guest : List.of(gone, silent, stopped, back)) {
      take(30, guest);
    }
    take(3, back);
    stop(stopped);

    morning();
    morning();
    String text = Mailbox.text(mailbox().await(MISSED, gone));
    assertThat(text).contains("15% off your next order", "On orders of $5 or more");
    final String code = Mailbox.find(CODE, text);
    assertThat(text).contains("/menu?coupon=" + code);
    settled();
    assertThat(mailbox().count(MISSED, gone)).isEqualTo(1);
    for (String none : List.of(silent, stopped, back)) {
      assertThat(mailbox().count(MISSED, none)).isZero();
    }

    // Somebody else at checkout, online and at the till.
    refused(online(newEmail(), code), 422, "COUPON_NOT_FOR_GUEST");
    refused(useCoupon(take(null, newEmail()), code), 422, "COUPON_NOT_FOR_GUEST");
    // The guest online, once; a cancelled order gives the code back, and the till takes it then.
    JsonNode used = json(online(gone, code).expectStatus().isCreated());
    assertThat(used.get("totals").get("discount").asString()).isEqualTo("5.70");
    refused(useCoupon(take(null, gone), code), 422, "COUPON_ALREADY_USED");
    move(manager, used.get("id").asString(), Map.of("status", "CANCELLED")).expectStatus().isOk();
    String atTill = take(null, null);
    useCoupon(atTill, code.toLowerCase(java.util.Locale.ROOT)).expectStatus().isOk();
    JsonNode result = email("WIN_BACK");
    assertThat(result.get("sent").asLong()).isEqualTo(1);
    assertThat(result.get("codesUsed").asLong()).isEqualTo(1);
    assertThat(result.get("sales").get(0).get("amount").asString())
        .isEqualTo(order(manager, atTill).get("totals").get("total").asString());
    // Owners don't find a guest's code among their own coupons.
    assertThat(read(owner, "/api/v1/coupons").toString()).doesNotContain(code);

    // The order brought them back, and another win-back waits for 90 days after this one.
    move(atTill, 30);
    shiftSends(45);
    morning();
    settled();
    assertThat(mailbox().count(MISSED, gone)).isEqualTo(1);
  }

  @Test
  void orderOrSwitchBetweenRunAndEmail_stopsIt_andSentCodesKeepWorking() throws Exception {
    on("WIN_BACK", winBack());
    String orders = agreed();
    String stops = agreed();
    take(30, orders);
    take(30, stops);
    BackgroundTasks.whilePaused(
        scheduler,
        () -> {
          morning();
          take(null, orders);
          stop(stops);
          return null;
        });
    settled();
    assertThat(mailbox().count(MISSED, orders)).isZero();
    assertThat(mailbox().count(MISSED, stops)).isZero();

    String first = agreed();
    take(30, first);
    morning();
    final String code = Mailbox.find(CODE, Mailbox.text(mailbox().await(MISSED, first)));
    settled();
    String second = agreed();
    take(30, second);
    BackgroundTasks.whilePaused(
        scheduler,
        () -> {
          morning();
          on("WIN_BACK", with(winBack(), "enabled", false));
          return null;
        });
    settled();
    assertThat(mailbox().count(MISSED, second)).isZero();
    useCoupon(take(null, first), code).expectStatus().isOk();
  }

  @Test
  void winBack_reachesBack_onlyWhenTheOwnerAsks() {
    String longAgo = agreed();
    String tooLongAgo = agreed();
    take(100, longAgo);
    take(250, tooLongAgo);
    on("WIN_BACK", winBack());
    morning();
    settled();
    assertThat(mailbox().count(MISSED, longAgo)).isZero();

    on("WIN_BACK", with(winBack(), "includePast", true));
    morning();
    mailbox().await(MISSED, longAgo);
    settled();
    assertThat(mailbox().count(MISSED, tooLongAgo)).isZero();
  }

  @Test
  void welcomeAndThankYou_comeTheDayAfter_andShareOneMonth() {
    String before = agreed();
    take(2, before);
    on("WELCOME", words("Welcome", "NONE", 1));
    on("THANK_YOU", with(words("Thanks a lot", "AMOUNT_OFF", 2), "amountOff", "5.00"));
    enabledDaysAgo(1);
    String fresh = agreed();
    String regular = agreed();
    take(1, fresh);
    take(10, regular);
    take(1, regular);

    morning();
    String welcome = Mailbox.text(mailbox().await("Welcome", fresh));
    assertThat(welcome).doesNotContain("Your code");
    String thanks = Mailbox.text(mailbox().await("Thanks a lot", regular));
    assertThat(thanks).contains("$5 off your next order");
    settled();
    assertThat(mailbox().count("Welcome", before)).isZero();
    assertThat(mailbox().count("Welcome", regular)).isZero();
    // A second order the same day would earn a thank-you, but they had an offer just now.
    take(1, fresh);
    morning();
    settled();
    assertThat(mailbox().count("Thanks a lot", fresh)).isZero();
    shiftSends(28);
    morning();
    mailbox().await("Thanks a lot", fresh);
  }

  @Test
  void birthday_givesOneTreatEachYear_toGuestsWhoEnteredItInTime() {
    on("BIRTHDAY", birthday());
    LocalDate day = LocalDate.now(morningZone()).plusDays(5);
    String early = agreed();
    String late = agreed();
    String silent = newEmail();
    born(early, day, 30);
    born(late, day, 1);
    born(silent, day, 30);
    assertThat(read(browser(tenant), "/api/v1/offer-emails/birthday-treat").get("treat").asString())
        .isEqualTo("A free Cola");

    morning();
    String text = Mailbox.text(mailbox().await("Happy birthday", early));
    assertThat(text).contains("A free Cola", "Add it to your order");
    final String code = Mailbox.find(CODE, text);
    settled();
    assertThat(mailbox().count("Happy birthday", late)).isZero();
    assertThat(mailbox().count("Happy birthday", silent)).isZero();
    // A new date in the same year brings no second one.
    LocalDate moved = day.minusDays(1);
    bornAgain(early, moved, 30);
    morning();
    settled();
    if (moved.getYear() == day.getYear()) {
      assertThat(mailbox().count("Happy birthday", early)).isEqualTo(1);
    }

    // Without the dish in the order the code says so, and waits for the next one.
    String burger = take(null, early, menu.burgerId());
    refused(useCoupon(burger, code), 422, "COUPON_NO_DISCOUNT");
    String cola = take(null, early);
    JsonNode free = json(useCoupon(cola, code).expectStatus().isOk());
    assertThat(free.get("totals").get("discount").asString()).isEqualTo("2.50");
  }

  @Test
  void reminder_comesThreeDaysBeforeTheEnd_onceAndOnlyForUnusedCodes() {
    on("WIN_BACK", with(winBack(), "remind", true));
    String waits = agreed();
    String used = agreed();
    take(30, waits);
    take(30, used);
    morning();
    final String code = Mailbox.find(CODE, Mailbox.text(mailbox().await(MISSED, waits)));
    String other = Mailbox.find(CODE, Mailbox.text(mailbox().await(MISSED, used)));
    settled();
    useCoupon(take(null, used), other).expectStatus().isOk();
    morning();
    settled();
    assertThat(reminders(waits)).isZero();

    endingIn(3);
    shiftSends(11);
    morning();
    settled();
    morning();
    settled();
    Awaitility.await().until(() -> reminders(waits) == 1);
    assertThat(reminders(used)).isZero();
    assertThat(code).isNotEmpty();
  }

  private long offersTo(String email) {
    return java.util.Arrays.stream(smtp.getReceivedMessages())
        .filter(message -> email.equals(Mailbox.to(message)))
        .filter(message -> Mailbox.text(message).contains("Advertisement from"))
        .count();
  }

  private long rows(String table) {
    return schemaOwner
        .jdbc()
        .sql("select count(*) from %s where tenant_id = :tenant".formatted(table))
        .param("tenant", tenant.getId())
        .query(Long.class)
        .single();
  }

  private long reminders(String email) {
    return java.util.Arrays.stream(smtp.getReceivedMessages())
        .filter(message -> email.equals(Mailbox.to(message)))
        .filter(message -> Mailbox.text(message).contains("here is your code again"))
        .count();
  }

  private Map<String, Object> winBack() {
    Map<String, Object> email = words(MISSED, "PERCENT_OFF", 30);
    email.put("percentOff", "15.00");
    email.put("minimumOrder", "5.00");
    return email;
  }

  private Map<String, Object> birthday() {
    return with(words("Happy birthday", "FREE_DISH", 7), "freeItemId", menu.colaId().toString());
  }

  private static Map<String, Object> words(String subject, String offer, int afterCount) {
    return new HashMap<>(
        Map.of(
            "enabled",
            true,
            "subject",
            subject,
            "message",
            "Dear guest,\nwe'd love to cook for you.",
            "offer",
            offer,
            "validDays",
            14,
            "afterCount",
            afterCount));
  }

  private static Map<String, Object> with(Map<String, Object> email, String name, Object value) {
    Map<String, Object> changed = new HashMap<>(email);
    changed.put(name, value);
    return changed;
  }

  private static Map<String, Object> without(Map<String, Object> email, String name) {
    Map<String, Object> changed = new HashMap<>(email);
    changed.remove(name);
    return changed;
  }

  private ResponseSpec change(String kind, long version, Map<String, Object> email) {
    return owner.send(
        HttpMethod.PUT,
        "%s/%s".formatted(EMAILS, kind),
        email,
        headers -> headers.setIfMatch("\"%d\"".formatted(version)));
  }

  private void on(String kind, Map<String, Object> email) {
    change(kind, email(kind).get("version").asLong(), email).expectStatus().isOk();
  }

  private JsonNode email(String kind) {
    for (JsonNode email : read(owner, EMAILS).get("emails")) {
      if (kind.equals(email.get("kind").asString())) {
        return email;
      }
    }
    throw new AssertionError("No " + kind);
  }

  /** A guest who wants offers; it took an order from before they count as a guest to get there. */
  private String agreed() {
    String email = newEmail();
    String id = json(online(email, null, true).expectStatus().isCreated()).get("id").asString();
    Awaitility.await().until(() -> TwoTenants.as(tenant, () -> offers.wanted(email)));
    move(manager, id, Map.of("status", "CANCELLED")).expectStatus().isOk();
    return email;
  }

  private void stop(String email) {
    schemaOwner
        .jdbc()
        .sql(
            "update offer_consents set agreed = false, stopped_at = now()"
                + " where tenant_id = :tenant and email = :email")
        .param("tenant", tenant.getId())
        .param("email", email)
        .update();
  }

  private ResponseSpec online(String email, String code) {
    return online(email, code, null);
  }

  private ResponseSpec online(String email, String code, Boolean offersByEmail) {
    Map<String, Object> order =
        new HashMap<>(
            Map.of(
                "fulfillment", "PICKUP",
                "paymentMethod", "CASH_ON_PICKUP",
                "tip", "0.00",
                "lines", List.of(Map.of("itemId", menu.burgerId(), "quantity", 4)),
                "guest", Map.of("name", "Asha", "email", email, "phone", "+12125550123")));
    if (code != null) {
      order.put("couponCode", code);
    }
    if (offersByEmail != null) {
      order.put("offersByEmail", offersByEmail);
    }
    return browser(tenant)
        .send(
            HttpMethod.POST,
            "/api/v1/locations/%s/orders".formatted(location),
            order,
            headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()));
  }

  /** An order of four colas at the till, for somebody or nobody; some days ago, or now. */
  private String take(Integer daysAgo, String email) {
    return take(daysAgo, email, menu.colaId());
  }

  private String take(Integer daysAgo, String email, UUID dish) {
    Map<String, Object> more = new HashMap<>();
    more.put("lines", List.of(Map.of("itemId", dish, "quantity", 4)));
    if (email != null) {
      more.put("guest", Map.of("name", "Asha", "email", email));
    }
    String id = json(takeOrder(cashier, more).expectStatus().isCreated()).get("id").asString();
    if (daysAgo != null) {
      move(id, daysAgo);
    }
    return id;
  }

  private void move(String order, int daysAgo) {
    schemaOwner
        .jdbc()
        .sql("update orders set placed_at = now() - make_interval(days => :days) where id = :id")
        .param("days", daysAgo)
        .param("id", UUID.fromString(order))
        .update();
  }

  private ResponseSpec useCoupon(String order, String code) {
    return cashier.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/coupon".formatted(order),
        Map.of("code", code),
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private void born(String email, LocalDate day, int enteredDaysAgo) {
    UUID user = saveUser(tenant, email, Role.CUSTOMER).getId();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into loyalty_members (id, tenant_id, user_id, balance, lifetime_points,
                                         birth_month, birth_day, birthday_set_at)
            values (uuidv7(), :tenant, :user, 0, 0, :month, :day,
                    now() - make_interval(days => :ago))
            """)
        .param("tenant", tenant.getId())
        .param("user", user)
        .param("month", day.getMonthValue())
        .param("day", day.getDayOfMonth())
        .param("ago", enteredDaysAgo)
        .update();
  }

  private void bornAgain(String email, LocalDate day, int enteredDaysAgo) {
    schemaOwner
        .jdbc()
        .sql(
            """
            update loyalty_members
               set birth_month = :month, birth_day = :day,
                   birthday_set_at = now() - make_interval(days => :ago)
             where user_id = (select id from users where tenant_id = :tenant and email = :email)
            """)
        .param("tenant", tenant.getId())
        .param("email", email)
        .param("month", day.getMonthValue())
        .param("day", day.getDayOfMonth())
        .param("ago", enteredDaysAgo)
        .update();
  }

  private void enabledDaysAgo(int days) {
    schemaOwner
        .jdbc()
        .sql(
            "update automatic_emails set enabled_at = now() - make_interval(days => :days)"
                + " where tenant_id = :tenant")
        .param("days", days)
        .param("tenant", tenant.getId())
        .update();
  }

  private void shiftSends(int days) {
    schemaOwner
        .jdbc()
        .sql(
            """
            update automatic_email_sends
               set planned_at = planned_at - make_interval(days => :days),
                   sent_at = sent_at - make_interval(days => :days)
             where tenant_id = :tenant
            """)
        .param("days", days)
        .param("tenant", tenant.getId())
        .update();
  }

  private void endingIn(int days) {
    schemaOwner
        .jdbc()
        .sql(
            "update automatic_email_sends set offer_ends = now() + make_interval(days => :days)"
                + " where tenant_id = :tenant")
        .param("days", days)
        .param("tenant", tenant.getId())
        .update();
  }

  /** Lets the day's run go over the restaurant as if its clock showed the morning. */
  private void morning() {
    var jdbc = schemaOwner.jdbc();
    jdbc.sql("delete from automatic_email_runs where tenant_id = :tenant")
        .param("tenant", tenant.getId())
        .update();
    setZone(morningZone().getId());
    TwoTenants.as(tenant, () -> planner.planToday(scheduler));
    setZone("America/New_York");
  }

  private void setZone(String zone) {
    schemaOwner
        .jdbc()
        .sql("update locations set time_zone = :zone where id = :id")
        .param("zone", zone)
        .param("id", location)
        .update();
  }

  /** A time zone in which it is between 11 and 12 in the morning now. */
  private static ZoneId morningZone() {
    int hour = ZonedDateTime.now(ZoneOffset.UTC).getHour();
    int ahead = Math.floorMod(11 - hour + 12, 24) - 12;
    // The sign of these names is the other way round.
    return ZoneId.of("Etc/GMT%+d".formatted(-ahead));
  }

  /** Waits until every planned email of this restaurant went out or was dropped. */
  private void settled() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .until(() ->
            schemaOwner
                    .jdbc()
                    .sql(
                        """
                        select count(*) from scheduled_tasks t
                          join automatic_email_sends s on t.task_instance = s.id::text
                         where s.tenant_id = :tenant
                        """)
                    .param("tenant", tenant.getId())
                    .query(Long.class)
                    .single()
                == 0);
  }
}
