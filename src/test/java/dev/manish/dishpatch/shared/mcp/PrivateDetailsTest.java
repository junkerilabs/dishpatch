package dev.manish.dishpatch.shared.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberType;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1-212-555-0148",
        "(212)-555-0148",
        "(212)5550148",
        "212-5550148",
        "212 555 01 48",
        "212.555.0148",
        "212/555-0148",
        "555-0148",
        "5550148",
        "212-555-0148x12",
        "212–555–0148",
        "２１２５５５０１４８",
        "+977 984-1234567",
        "977 9841234567",
        "44 20 7946 0958",
        "0044 20 7946 0958",
        "020 7946 0958",
        "07700 900123",
        "01-23-45-67-89",
        "9123 4567",
        "jo @gmail.com",
        "jo@ gmail.com",
        "jo @ mail.example.co.uk",
        "jörg.o'neil+momo@exämple.de"
      })
  void waysToReachSomeone_areReplaced_howeverTheyAreWritten(String typed) {
    assertThat(PrivateDetails.without(typed)).isEqualTo("[masked]");
    assertThat(PrivateDetails.without("Ask for Jo, %s, after 6:30 PM".formatted(typed)))
        .isEqualTo("Ask for Jo, [masked], after 6:30 PM");
    assertThat(PrivateDetails.without("Order MS-261219-7 of 2026-03-14 12:00: %s".formatted(typed)))
        .isEqualTo("Order MS-261219-7 of 2026-03-14 12:00: [masked]");
  }

  @ParameterizedTest
  @ValueSource(strings = {"212 555 0148", "977 9841234567", "jo @ example.com"})
  void spacesThatDoNotBreakTheLine_changeNothing(String typed) {
    String copied = typed.replace(' ', (char) 0xA0);

    assertThat(PrivateDetails.without(copied)).isEqualTo("[masked]");
  }

  /** An example from every country, as people there and abroad write it, with no plus sign. */
  @ParameterizedTest
  @EnumSource(
      value = PhoneNumberFormat.class,
      names = {"NATIONAL", "INTERNATIONAL"})
  void numbersOfEveryCountry_areReplaced_withoutTheirPlusSign(PhoneNumberFormat format) {
    PhoneNumberUtil numbers = PhoneNumberUtil.getInstance();
    assertThat(numbers.getSupportedRegions())
        .map(region -> numbers.getExampleNumberForType(region, PhoneNumberType.MOBILE))
        .filteredOn(Objects::nonNull)
        .map(number -> numbers.format(number, format).replace("+", ""))
        .filteredOn(typed -> typed.replaceAll("\\D", "").length() >= 8)
        .hasSizeGreaterThan(150)
        .allSatisfy(typed ->
            assertThat(PrivateDetails.without(typed).replaceAll("\\D", ""))
                .as(typed)
                .hasSizeLessThan(4));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Order MS-1042 and MS-261219-7",
        "12345.67 USD of 1234567.89 USD",
        "$1,234,567.00 or $12345678",
        "2026-12-01 to 2026-12-30",
        "2026-12-30T18:05-06:00",
        "03/14/2026, 14.03.2026 and 3-14-2026 12:00",
        "11:00-14:00, 17:00-22:00",
        "Table 12, 4 people at 6:30 PM",
        "2 x 330 ml, 1 x 1000 ml",
        "meet @ 5.30 or so",
        "programs-6f1c2d34-5123-4567-8901-234567890123"
      })
  void otherNumbers_stayReadable(String told) {
    assertThat(PrivateDetails.without(told)).isEqualTo(told);
  }

  @Test
  void answer_losesThem_howeverDeep() {
    JsonNode answer =
        JsonMapper.shared()
            .readTree(
                """
                {"orderNumber": "2125550123", "nextCursor": "Y3Vyc29y", "code": "20261231",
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
                    {"orderNumber": "2125550123", "nextCursor": "Y3Vyc29y", "code": "20261231",
                     "guest": {"guestName": "Ana"},
                     "notes": ["call [masked]", ["or [masked]"]],
                     "orders": [{"guestWrittenNote": "[masked]"}]}
                    """));
  }
}
