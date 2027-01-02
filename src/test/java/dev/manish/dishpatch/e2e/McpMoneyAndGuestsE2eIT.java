package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

/**
 * What an assistant says about money paid out and back, reviews, bookings, rewards, coupons, guests
 * and the activity log is what the admin shows, without a way to reach a guest (KAN-398).
 */
class McpMoneyAndGuestsE2eIT extends McpToolE2eTest {

  private static final String PAYOUTS = "heyord_list_payouts";
  private static final String REFUNDS = "heyord_list_refunds";
  private static final String DISPUTES = "heyord_list_disputes";
  private static final String REVIEWS = "heyord_list_reviews";
  private static final String BOOKINGS = "heyord_list_reservations";
  private static final String PROGRAM = "heyord_get_loyalty_stats";
  private static final String REWARDS_USED = "heyord_list_reward_redemptions";
  private static final String COUPONS = "heyord_list_coupons";
  private static final String COUPON = "heyord_get_coupon_stats";
  private static final String GUESTS = "heyord_list_guests";
  private static final String ACTIVITY = "heyord_list_activity";
  private static final int LONGEST_ANSWER = 75_000;

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void payouts_areWhatStripeSays_withoutTheAccount_andOneLocationWithoutStripeHidesNone() {
    stripeAccounts.connect(tenant, downtown, true);
    String payouts =
        """
        {"object":"list","has_more":%s,"data":[
         {"id":"po_new","object":"payout","amount":214,"currency":"usd","status":"in_transit",
          "arrival_date":4070908800,"automatic":true,
          "destination":{"id":"ba_1","object":"bank_account","bank_name":"CHASE","last4":"6789",
           "routing_number":"110000000","account_holder_name":"Private"}},
         {"id":"po_old","object":"payout","amount":500,"currency":"usd","status":"failed",
          "arrival_date":1798070400,"automatic":false,"failure_code":"account_closed"}]}
        """;
    // The month's payouts are asked for by day and read to the end; the list is one page of more.
    stub("/v1/payouts\\?.*arrival_date.*", payouts.formatted(false));
    stub("/v1/payouts\\?(?!.*arrival_date).*", payouts.formatted(true));
    stub("/v1/balance_transactions.*", "{\"object\":\"list\",\"has_more\":false,\"data\":[]}");
    stub(
        "/v1/balance(\\?.*)?",
        """
        {"object":"balance","available":[{"amount":0,"currency":"usd"}],
         "pending":[{"amount":120635,"currency":"usd"}]}
        """);

    JsonNode one = ownersAssistant.ask(PAYOUTS, Map.of("location", "Downtown"));
    JsonNode all = ownersAssistant.ask(PAYOUTS, Map.of());

    JsonNode there = one.path("locations").path(0);
    assertThat(there.path("nextPayout").path("amount").asString()).isEqualTo("2.14 USD");
    assertThat(there.path("nextPayout").path("arrives").asString()).isEqualTo("2099-01-01");
    assertThat(there.path("stillProcessing").path(0).asString()).isEqualTo("1206.35 USD");
    assertThat(each(there.path("latest"), "status")).containsExactly("IN_TRANSIT", "FAILED");
    assertThat(there.path("latest").path(1).path("problem").asString()).contains("closed");
    assertThat(there.path("nextCursor").asString()).isNotEmpty();
    // The cursor is signed, and its random letters and digits can spell any of these.
    assertThat(one.toString().replace(there.path("nextCursor").asString(), ""))
        .doesNotContain("6789", "CHASE", "po_", "ba_", "11000", "Private");
    assertThat(each(all.path("locations"), "location"))
        .containsExactly("Airport", "Downtown", "Harbor");
    assertThat(all.path("locations").path(0).path("notKnown").asString()).isNotEmpty();
    assertThat(all.path("locations").path(1).path("nextPayout").path("amount").asString())
        .isEqualTo("2.14 USD");
  }

  @Test
  void moneyActivityAndCoupons_areTheOwnersAlone() {
    Assistant manager = managersAssistant(downtown);

    for (Map.Entry<String, Map<String, Object>> asked :
        Map.<String, Map<String, Object>>of(
                PAYOUTS, Map.of(),
                ACTIVITY, Map.of(),
                COUPONS, Map.of(),
                COUPON, Map.of("code", "SAVE2"))
            .entrySet()) {
      assertThat(manager.askInVain(asked.getKey(), asked.getValue()))
          .as(asked.getKey())
          .isEqualTo(
              "Only an owner of the restaurant can read this, and this chat was connected by a"
                  + " manager.");
    }
  }

  /** Every contact field of a guest is filled, and every tool is asked. */
  @Test
  void whatIsKnownOfGuest_isTold_butNotHowToReachThem() {
    final GuestRecords guest = GuestRecords.save(this, tenant, downtown);
    stripeAccounts.connect(tenant, downtown, true);

    JsonNode refund = ownersAssistant.ask(REFUNDS, Map.of()).path("refunds").path(0);
    JsonNode dispute = ownersAssistant.ask(DISPUTES, Map.of()).path("disputes").path(0);
    JsonNode day =
        ownersAssistant
            .ask(BOOKINGS, Map.of("location", "Downtown", "date", "2027-02-14"))
            .path("locations")
            .path(0);
    JsonNode review =
        ownersAssistant
            .ask(REVIEWS, Map.of("location", "Downtown"))
            .path("locations")
            .path(0)
            .path("reviews")
            .path(0);
    JsonNode used = ownersAssistant.ask(REWARDS_USED, Map.of()).path("redemptions").path(0);
    JsonNode known = ownersAssistant.ask(GUESTS, Map.of()).path("guests").path(0);
    JsonNode order = ownersAssistant.ask("heyord_get_order", Map.of("orderNumber", "DL-1"));

    String masked = "Call me at [masked] or write to [masked]";
    assertThat(refund.path("orderNumber").asString()).isEqualTo("DL-1");
    assertThat(refund.path("amount").asString()).isEqualTo("1.00 USD");
    assertThat(refund.path("reason").asString()).isEqualTo(masked);
    assertThat(dispute.path("orderNumber").asString()).isEqualTo("DL-1");
    assertThat(dispute.path("amount").asString()).isEqualTo("2.50 USD");
    assertThat(dispute.path("status").asString()).isEqualTo("NEEDS_RESPONSE");
    assertThat(day.path("guestsExpected").asInt()).isEqualTo(4);
    assertThat(day.path("bookings").path(0).path("at").asString())
        .isEqualTo("2027-02-14T18:30:00-06:00");
    assertThat(day.path("bookings").path(0).path("guestName").asString()).isEqualTo("Ana");
    assertThat(day.path("bookings").path(0).path("guestWrittenNote").asString()).isEqualTo(masked);
    assertThat(review.path("guestWrittenReview").asString())
        .as("given as what a guest wrote, instructions and all")
        .isEqualTo(GuestRecords.REVIEW);
    assertThat(used.path("guestName").asString()).isEqualTo("Ana");
    assertThat(used.path("usedFor").asString()).isEqualTo("Free chai");
    assertThat(used.path("points").asInt()).isEqualTo(100);
    assertThat(known.path("guestName").asString()).isEqualTo("Ana");
    assertThat(known.path("orders").asInt()).isEqualTo(1);
    assertThat(known.path("rewardsPoints").asInt()).isEqualTo(80);
    assertThat(order.path("deliveryArea").asString()).isEqualTo("Austin");
    for (JsonNode tool : ownersAssistant.tools()) {
      String name = tool.path("name").asString();
      String told = ownersAssistant.call(name, needed(tool)).toString();
      assertThat(told).as(name).doesNotContain(guest.neverTold());
    }
  }

  @Test
  void rewardsProgram_hasTheAdminsFigures() {
    GuestRecords.save(this, tenant, downtown);

    JsonNode program = ownersAssistant.ask(PROGRAM, Map.of());

    String[] days = program.path("period").asString().split(" to ");
    JsonNode shown =
        admin(
            owner,
            "/api/v1/loyalty/stats?from=%s&to=%s&timeZone=%s"
                .formatted(days[0], days[1], program.path("timeZone").asString()));
    assertThat(program.path("programOn").asBoolean()).isFalse();
    Map.of(
            "pointsGiven", "issued",
            "pointsUsed", "redeemed",
            "activeMembers", "activeMembers",
            "membersWithPointsNow", "membersWithPoints",
            "pointsHeldNow", "outstandingPoints")
        .forEach((told, theirs) ->
            assertThat(program.path(told).asLong())
                .as(told)
                .isPositive()
                .isEqualTo(shown.path(theirs).asLong()));
    JsonNode reward = program.path("mostUsedRewards").path(0);
    assertThat(reward.path("reward").asString()).isEqualTo("Free chai");
    assertThat(reward.path("timesUsed").asInt()).isEqualTo(1);
  }

  @Test
  void coupons_areListedWithTheirLimits_andHowOneDid() {
    order(downtown, "DT-1", "2026-03-14T17:00:00Z");

    JsonNode coupon = ownersAssistant.ask(COUPONS, Map.of()).path("coupons").path(0);
    JsonNode stats = ownersAssistant.ask(COUPON, Map.of("code", "save2"));

    assertThat(coupon.path("code").asString()).isEqualTo("SAVE2");
    assertThat(coupon.path("takesOff").asString()).isEqualTo("2.00 USD off");
    assertThat(coupon.path("limits")).isEmpty();
    assertThat(stats.path("coupon").path("code").asString()).isEqualTo("SAVE2");
    assertThat(stats.path("used").asInt()).isZero();
    assertThat(ownersAssistant.ask(COUPONS, Map.of("archived", true)).path("coupons")).isEmpty();
    assertThat(ownersAssistant.askInVain(COUPON, Map.of("code", "NOPE")))
        .isEqualTo("No coupon has this code.");
  }

  @Test
  void activity_saysWhoDidWhat_andFromWhereNot() {
    change(HttpMethod.PUT, "/api/v1/admin/program-access-settings", Map.of("allowed", true));

    JsonNode log = ownersAssistant.ask(ACTIVITY, Map.of());

    JsonNode shown = admin(owner, "/api/v1/audit-events?size=30");
    assertThat(each(log.path("entries"), "action"))
        .isNotEmpty()
        .containsExactlyElementsOf(each(shown.path("content"), "action"));
    JsonNode signIn =
        ownersAssistant
            .ask(ACTIVITY, Map.of("action", "SIGN_IN_SUCCEEDED"))
            .path("entries")
            .path(0);
    assertThat(signIn.path("doneBy").asString()).isEqualTo("Ana");
    assertThat(signIn.path("role").asString()).isEqualTo("OWNER");
    assertThat(log.toString()).doesNotContain("127.0.0.1", "0:0:0:0");
  }

  @Test
  void managersAssistant_neverSeesAnotherLocationsGuests() {
    GuestRecords.save(this, tenant, downtown);
    Assistant assistant = managersAssistant(airport);

    assertThat(assistant.ask(REFUNDS, Map.of()).path("refunds")).isEmpty();
    assertThat(assistant.ask(DISPUTES, Map.of()).path("disputes")).isEmpty();
    assertThat(assistant.ask(GUESTS, Map.of()).path("guests")).isEmpty();
    for (String tool : List.of(BOOKINGS, REVIEWS)) {
      assertThat(each(assistant.ask(tool, Map.of()).path("locations"), "location"))
          .as(tool)
          .containsExactly("Airport");
    }
    for (String tool : List.of(REFUNDS, DISPUTES, BOOKINGS, REVIEWS, GUESTS)) {
      assertThat(assistant.askInVain(tool, Map.of("location", "Downtown")))
          .as(tool)
          .isEqualTo(assistant.askInVain(tool, Map.of("location", "Atlantis")));
    }
  }

  @Test
  void disputesOfOneLocation_areAllReached_pageByPage() {
    GuestRecords.save(this, tenant, downtown);
    jdbc.sql(
            """
            insert into disputes (id, tenant_id, order_id, payment_id, location_id, external_id,
                                  charge_id, amount, currency, reason, status, created_at)
            select gen_random_uuid(), d.tenant_id, d.order_id, d.payment_id, d.location_id,
                   d.external_id || n, d.charge_id, n, d.currency, d.reason, d.status,
                   d.created_at - n * interval '1' minute
              from disputes d cross join generate_series(1, 24) n where d.tenant_id = :tenant
            """)
        .param("tenant", tenant.getId())
        .update();

    JsonNode first = ownersAssistant.ask(DISPUTES, Map.of("location", "Downtown"));
    JsonNode second =
        ownersAssistant.ask(
            DISPUTES,
            Map.of("location", "Downtown", "cursor", first.path("nextCursor").asString()));

    assertThat(first.path("count").asInt()).isEqualTo(25);
    assertThat(first.path("disputes")).hasSize(20);
    assertThat(each(second.path("disputes"), "amount"))
        .containsExactly("20.00 USD", "21.00 USD", "22.00 USD", "23.00 USD", "24.00 USD");
    assertThat(second.has("nextCursor")).isFalse();
    JsonNode everywhere = ownersAssistant.ask(DISPUTES, Map.of());
    assertThat(everywhere.path("disputes")).hasSize(10);
    assertThat(everywhere.has("nextCursor")).isFalse();
  }

  @Test
  void guestOfTheTill_isListed_withoutTheNameNobodyAsked() {
    GuestRecords.save(this, tenant, downtown);
    jdbc.sql(
            """
            update orders
               set customer_id = null, guest_name = null, guest_phone = null,
                   guest_email = 'nameless@e2e.test', channel = 'TILL', payment_method = 'CASH_AT_TILL'
             where tenant_id = ?
            """)
        .param(tenant.getId())
        .update();
    // Named and priced by staff, so they are on no menu.
    jdbc.sql("update order_items set menu_item_id = null where tenant_id = ?")
        .param(tenant.getId())
        .update();

    JsonNode guests = ownersAssistant.ask(GUESTS, Map.of()).path("guests");

    assertThat(guests).hasSize(1);
    assertThat(guests.path(0).has("guestName")).isFalse();
    assertThat(guests.path(0).path("orders").asInt()).isEqualTo(1);
    for (JsonNode tool : ownersAssistant.tools()) {
      String name = tool.path("name").asString();
      assertThat(ownersAssistant.call(name, needed(tool)).toString())
          .as(name)
          .doesNotContain("could not be read");
    }
  }

  @Test
  void contactAtTheCutOfLongReview_isNotToldByHalf() {
    String phone = GuestRecords.PHONE_AS_TYPED;
    jdbc.sql(
            """
            insert into reviews (id, tenant_id, location_id, reviewer_name, rating, body,
                                 reviewed_at, source)
            values (gen_random_uuid(), :tenant, :location, 'Ana', 5, :body, now(), 'GOOGLE')
            """)
        .param("tenant", tenant.getId())
        .param("location", downtown)
        .param("body", "%s %s%s".formatted("m".repeat(991), phone, " momo".repeat(100)))
        .update();

    JsonNode review =
        ownersAssistant
            .ask(REVIEWS, Map.of("location", "Downtown"))
            .path("locations")
            .path(0)
            .path("reviews")
            .path(0);

    assertThat(review.path("guestWrittenReview").asString())
        .hasSize(1000)
        .endsWith("m [masked]")
        .doesNotContain("512");
    assertThat(review.path("cutShort").asBoolean()).isTrue();
  }

  @Test
  void longReviews_arriveInPagesThatFit() {
    jdbc.sql(
            """
            insert into reviews (id, tenant_id, location_id, reviewer_name, rating, body,
                                 reviewed_at, source)
            select gen_random_uuid(), :tenant, :location, 'Guest ' || n, 5, repeat('momo ', 1000),
                   now() - n * interval '1' minute, 'GOOGLE'
              from generate_series(1, 45) n
            """)
        .param("tenant", tenant.getId())
        .param("location", downtown)
        .update();

    JsonNode first = ownersAssistant.ask(REVIEWS, Map.of("location", "Downtown"));
    JsonNode page = first.path("locations").path(0);
    JsonNode next =
        ownersAssistant
            .ask(
                REVIEWS,
                Map.of("location", "Downtown", "cursor", page.path("nextCursor").asString()))
            .path("locations")
            .path(0);

    assertThat(first.toString()).hasSizeLessThan(LONGEST_ANSWER);
    assertThat(page.path("count").asInt()).isEqualTo(45);
    assertThat(page.path("reviews").path(0).path("cutShort").asBoolean()).isTrue();
    int size = page.path("reviews").size();
    assertThat(each(page.path("reviews"), "guestName"))
        .containsExactlyElementsOf(
            IntStream.rangeClosed(1, size).mapToObj("Guest %d"::formatted).toList());
    assertThat(next.path("reviews").path(0).path("guestName").asString())
        .isEqualTo("Guest %d".formatted(size + 1));
  }

  private void change(HttpMethod method, String path, Object body) {
    owner.send(method, path, body, headers -> {}).expectStatus().is2xxSuccessful();
  }

  private void stub(String url, String body) {
    stripeApi.stubFor(
        get(urlMatching(url))
            .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
  }
}
