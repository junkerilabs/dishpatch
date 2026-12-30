package dev.manish.dishpatch.shared.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What no answer to an assistant may hold, wherever it stands (KAN-398). */
class PrivateDetailsTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "id",
        "orderId",
        "tenantId",
        "locationIds",
        "email",
        "guestEmail",
        "phone",
        "customerPhone",
        "deliveryAddress",
        "line1",
        "postalCode",
        "zip",
        "birthday",
        "birthMonth",
        "deliveryInstructions",
        "last4",
        "card",
        "bank",
        "savedCard",
        "device",
        "pairedDevice",
        "ip",
        "actorIp",
        "userAgent",
        "stripeAccount",
        "externalId",
        "providerId"
      })
  void fieldsNamedAfterSuchDetails_arePrivate(String name) {
    assertThat(PrivateDetails.isPrivate(name)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "paid",
        "orderNumber",
        "guestName",
        "deliveryArea",
        "cardSales",
        "discount",
        "guestWrittenNote",
        "tip",
        "description",
        "nextCursor",
        "validUntil"
      })
  void otherFields_areNot(String name) {
    assertThat(PrivateDetails.isPrivate(name)).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "write to ana@example.com please|write to [masked] please",
        "call +12125550123 when ready|call [masked] when ready",
        "call (212) 555-0123 when ready|call [masked] when ready",
        "call 2125550123 when ready|call [masked] when ready",
        "charge 4242 4242 4242 4242|charge [masked]",
        "see pi_3PqLkS2eZvKYlo2C|see [masked]",
        "no onions, 2 forks, by 6:30 PM|no onions, 2 forks, by 6:30 PM",
        "2026-03-14 12:00|2026-03-14 12:00",
        "1204.50 USD|1204.50 USD"
      })
  void typedDetails_areReplaced_andOtherWordsStay(String typed, String told) {
    assertThat(PrivateDetails.without(typed)).isEqualTo(told);
  }

  @Test
  void answer_losesThem_howeverDeep() {
    JsonNode answer =
        JsonMapper.shared()
            .readTree(
                """
                {"orderNumber": "2125550123", "nextCursor": "Y3Vyc29y",
                 "guest": {"id": 7, "guestName": "Ana", "email": "ana@example.com",
                           "address": {"line1": "5 Elm St", "city": "Austin"}},
                 "notes": ["call 2125550123", ["or ana@example.com"]],
                 "orders": [{"guestWrittenNote": "ana@example.com", "customerId": null}]}
                """);

    PrivateDetails.removeFrom(answer);

    assertThat(answer)
        .isEqualTo(
            JsonMapper.shared()
                .readTree(
                    """
                    {"orderNumber": "2125550123", "nextCursor": "Y3Vyc29y",
                     "guest": {"guestName": "Ana"},
                     "notes": ["call [masked]", ["or [masked]"]],
                     "orders": [{"guestWrittenNote": "[masked]"}]}
                    """));
  }
}
