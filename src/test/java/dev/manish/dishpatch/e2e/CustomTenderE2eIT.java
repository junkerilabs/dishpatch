package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** A manager adds the restaurant's own ways to pay, and staff take them at the till (KAN-461). */
class CustomTenderE2eIT extends TillE2eTest {

  @Test
  void added_paysAnOrder_andHasItsOwnLineInTheReport() {
    final String session = openDrawer(cashier, "50.00").get("id").asString();
    JsonNode added = saved(List.of(tender("House voucher"), tender(" Campus Eats ")));
    assertThat(names(added)).containsExactly("House voucher", "Campus Eats");
    assertThat(read(cashier, tenders())).isEqualTo(added);
    String voucher = id(added, 0);
    String order = takeOrder(cashier);

    JsonNode paid = json(pay(order, voucher, "V-1042").expectStatus().isCreated());

    assertThat(paid.get("type").asString()).isEqualTo("CUSTOM_TENDER");
    assertThat(paid.get("amount").asString()).isEqualTo(TWO_COLAS);
    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CUSTOM_TENDER");
    assertThat(after.get("customTenderName").asString()).isEqualTo("House voucher");
    assertThat(after.get("tenders").get(0).get("reference").asString()).isEqualTo("V-1042");
    refused(pay(order, voucher, "V-1042"), 409, "ORDER_ALREADY_PAID");
    assertThat(read(manager, drawers() + "/" + session).get("expected").asString())
        .isEqualTo("50.00");
    JsonNode listed = read(cashier, "/api/v1/orders").get("orders").get(0);
    assertThat(listed.get("customTenderName").asString()).isEqualTo("House voucher");

    // Renamed, the order keeps its name and the report has one line, by the newest name.
    saved(List.of(kept(added, 1, "Campus Eats", true), kept(added, 0, "Gift voucher", true)));
    assertThat(order(cashier, order).get("customTenderName").asString()).isEqualTo("House voucher");
    pay(takeOrder(cashier), voucher, null).expectStatus().isCreated();
    pay(takeOrder(cashier), id(added, 1), null).expectStatus().isCreated();
    JsonNode report = read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);
    assertThat(report.get("customTenders").valueStream())
        .extracting(row -> row.get("name").asString(), row -> row.get("orders").asInt())
        .containsExactly(tuple("Gift voucher", 2), tuple("Campus Eats", 1));
    assertThat(report.get("byPaymentMethod").valueStream())
        .filteredOn(row -> row.get("orders").asInt() > 0)
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("paymentMethod").asString()).isEqualTo("CUSTOM_TENDER");
          assertThat(row.get("orders").asInt()).isEqualTo(3);
        });
    assertThat(report.get("totals").get("deliveryServiceTax").asDouble()).isZero();
  }

  @Test
  void hidden_leavesTheTills_andItsOrdersCanStillBeGivenBack() {
    JsonNode added = saved(List.of(tender("House voucher")));
    String voucher = id(added, 0);
    final String paid = takeOrder(cashier);
    pay(paid, voucher, null).expectStatus().isCreated();

    JsonNode hidden = saved(List.of(kept(added, 0, "House voucher", false)));

    assertThat(hidden.get("tenders").get(0).get("shown").asBoolean()).isFalse();
    refused(pay(takeOrder(cashier), voucher, null), 422, "CUSTOM_TENDER_NOT_OFFERED");
    refused(
        pay(takeOrder(cashier), UUID.randomUUID().toString(), null),
        422,
        "CUSTOM_TENDER_NOT_OFFERED");
    final Map<String, Object> dollar = Map.of("kind", "AMOUNT", "amount", "1.00", "reason", "Late");
    final String path = "/api/v1/orders/%s/".formatted(paid);
    refused(withKey(manager, path + "card-machine-refunds", dollar), 422, "REFUND_NOT_REFUNDABLE");
    withKey(cashier, path + "custom-tender-refunds", dollar).expectStatus().isForbidden();
    withKey(manager, path + "custom-tender-refunds", dollar).expectStatus().isCreated();
    JsonNode after = order(cashier, paid);
    assertThat(after.get("payment").asString()).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(after.get("tenders").get(1).get("type").asString()).isEqualTo("CUSTOM_TENDER");
  }

  @Test
  void change_isForManagersOnly_andRefusesWhatStaffCouldNotTellApart() {
    JsonNode added = saved(List.of(tender("House voucher")));

    invalid(List.of(kept(added, 0, "House voucher", true), tender("HOUSE voucher ")));
    invalid(List.of(kept(added, 0, "House voucher", true), tender("DoorDash")));
    invalid(List.of(tender("Campus Eats")));
    List<Map<String, Object>> many =
        new ArrayList<>(List.of(kept(added, 0, "House voucher", true)));
    IntStream.range(0, 15).forEach(i -> many.add(tender("Way " + i)));
    invalid(many);
    save(owner, List.of(tender("x".repeat(25))), etag()).expectStatus().isBadRequest();
    save(owner, List.of(kept(added, 0, " ", true)), etag()).expectStatus().isBadRequest();
    save(owner, List.of(kept(added, 0, "Voucher", true)), "\"0\"").expectStatus().isEqualTo(412);
    // A PIN never opens the settings.
    save(manager, List.of(), etag()).expectStatus().isForbidden();
    assertThat(read(cashier, tenders())).isEqualTo(added);
  }

  @Test
  void deliveryServices_areOff_untilSwitchedOn() {
    String order = takeOrder(cashier);
    assertThat(shownServices(read(cashier, tenders()))).isEmpty();
    assertThat(features()).contains("CUSTOM_TENDERS").doesNotContain("DELIVERY_SERVICE_PAYMENTS");

    final JsonNode on =
        json(
            save(owner, List.of(), List.of("UBER_EATS", "DOORDASH"), etag()).expectStatus().isOk());

    assertThat(shownServices(on)).containsExactly("DOORDASH", "UBER_EATS");
    assertThat(read(cashier, tenders())).isEqualTo(on);
    assertThat(features()).contains("DELIVERY_SERVICE_PAYMENTS");
    // An admin that doesn't know the services leaves them as they are.
    JsonNode added = saved(List.of(tender("House voucher")));
    assertThat(shownServices(added)).containsExactly("DOORDASH", "UBER_EATS");

    final String before = etag();
    final List<Map<String, Object>> voucher = List.of(kept(added, 0, "House voucher", true));
    assertThat(
            shownServices(
                json(save(owner, voucher, List.of("DOORDASH"), before).expectStatus().isOk())))
        .containsExactly("DOORDASH");
    save(owner, voucher, List.of(), before).expectStatus().isEqualTo(412);
    assertThat(shownServices(json(save(owner, voucher, List.of(), etag()).expectStatus().isOk())))
        .isEmpty();
    assertThat(features()).doesNotContain("DELIVERY_SERVICE_PAYMENTS");
    save(owner, voucher, List.of("GRUBHUB"), before).expectStatus().isEqualTo(412);
    save(owner, voucher, List.of("POSTMATES"), etag()).expectStatus().isBadRequest();

    // A till that hasn't read the change yet still records what the guest paid.
    withKey(
            cashier,
            "/api/v1/orders/%s/delivery-service-payments".formatted(order),
            Map.of("service", "GRUBHUB"))
        .expectStatus()
        .isCreated();
    assertThat(order(cashier, order).get("paymentMethod").asString()).isEqualTo("GRUBHUB");
    assertThat(shownServices(read(cashier, tenders()))).isEmpty();
  }

  private List<String> features() {
    ApiSession device = browser(tenant);
    device
        .post("/api/v1/auth/device", Map.of("credential", till.credential()))
        .expectStatus()
        .isOk();
    return read(device, "/api/v1/device")
        .get("features")
        .valueStream()
        .map(JsonNode::asString)
        .toList();
  }

  private static List<String> shownServices(JsonNode list) {
    return list.get("services").valueStream().map(JsonNode::asString).toList();
  }

  private JsonNode saved(List<Map<String, Object>> wanted) {
    return json(save(owner, wanted, etag()).expectStatus().isOk());
  }

  private void invalid(List<Map<String, Object>> wanted) {
    refused(save(owner, wanted, etag()), 422, "CUSTOM_TENDERS_INVALID");
  }

  private ResponseSpec save(ApiSession by, List<Map<String, Object>> wanted, String version) {
    return by.send(
        HttpMethod.PUT,
        tenders(),
        Map.of("tenders", wanted),
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private ResponseSpec save(
      ApiSession by, List<Map<String, Object>> wanted, List<String> services, String version) {
    return by.send(
        HttpMethod.PUT,
        tenders(),
        Map.of("tenders", wanted, "services", services),
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private String etag() {
    return owner.get(tenders()).returnResult(String.class).getResponseHeaders().getETag();
  }

  private ResponseSpec pay(String order, String tender, String reference) {
    return withKey(
        cashier,
        "/api/v1/orders/%s/custom-tender-payments".formatted(order),
        reference == null
            ? Map.of("tenderId", tender)
            : Map.of("tenderId", tender, "reference", reference));
  }

  private String tenders() {
    return "/api/v1/locations/%s/custom-tenders".formatted(location);
  }

  private static Map<String, Object> tender(String name) {
    return Map.of("name", name, "shown", true);
  }

  private static Map<String, Object> kept(JsonNode list, int at, String name, boolean shown) {
    return Map.of("id", id(list, at), "name", name, "shown", shown);
  }

  private static String id(JsonNode list, int at) {
    return list.get("tenders").get(at).get("id").asString();
  }

  private static List<String> names(JsonNode list) {
    return list.get("tenders").valueStream().map(one -> one.get("name").asString()).toList();
  }
}
