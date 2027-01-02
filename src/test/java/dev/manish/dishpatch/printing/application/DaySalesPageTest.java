package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.DaySales;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.printing.domain.PrinterProfile;
import dev.manish.dishpatch.printing.domain.ReceiptCharset;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DaySalesPageTest {

  /** A day at the counter and on the website. */
  static DaySales day() {
    return sales(
        Optional.empty(),
        List.of(
            new DaySales.Seller(
                Optional.of(UUID.randomUUID()),
                Optional.of("Mina R."),
                OrderChannel.TILL,
                part(3, "90.00", "0.00")),
            new DaySales.Seller(
                Optional.of(UUID.randomUUID()),
                Optional.empty(),
                OrderChannel.TILL,
                part(1, "20.00", "0.00")),
            new DaySales.Seller(
                Optional.empty(),
                Optional.empty(),
                OrderChannel.WEBSITE,
                part(1, "15.00", "0.00"))));
  }

  @Test
  void everyonesDay_listsPaymentsPeopleAndDishes() {
    assertThat(print(day()))
        .isEqualToNormalizingWhitespace(
            """
            SALES
            Thai Garden
            Jan 2, 2027
            As of 5:00 PM
            =
            Orders 5
            Food and drink $100.00
            Sales $125.00
            Refunded -$5.00
            -
            Ways to pay
            Card at till (4) $110.00
            House voucher (1) $15.00
            -
            By person
            Mina R. (3) $90.00
            Former staff (1) $20.00
            Website (1) $15.00
            -
            Tips by person
            Mina R. $32.50
            $12.50 by card, $20.00 in cash
            Website $6.00
            -
            By dish
            12 x Momo $96.00
            2 x Chiya $4.00
            -
            Taken off after sending
            2 x Momo $16.00
            12-0007, 1:30 PM, Mina R.
            Guest changed their mind
            Allowed by Asha K.
            -
            Cash taken, order not sent
            FC-0042 $6.40
            2:10 PM, removed by Asha K.
            ITEM_NOT_FOUND
            """);
  }

  @Test
  void onePersonsDay_isUnderTheirName_withoutTheOthers() {
    assertThat(print(sales(Optional.of("Mina R."), List.of())))
        .contains("Mina R.", "By dish")
        .doesNotContain("By person");
  }

  private static DaySales sales(Optional<String> person, List<DaySales.Seller> sellers) {
    return new DaySales(
        UUID.randomUUID(),
        LocalDate.of(2027, 1, 2),
        Instant.parse("2027-01-02T23:00:00Z"),
        person,
        part(5, "125.00", "5.00"),
        sellers,
        List.of(
            new DaySales.Payment("CARD_AT_TILL", Optional.empty(), part(4, "110.00", "0.00")),
            new DaySales.Payment(
                "CUSTOM_TENDER", Optional.of("House voucher"), part(1, "15.00", "0.00"))),
        List.of(
            new DaySales.Dish(Optional.of(UUID.randomUUID()), "Momo", 12, usd("96.00")),
            new DaySales.Dish(Optional.empty(), "Chiya", 2, usd("4.00"))),
        List.of(
            new DaySales.TakenOff(
                Instant.parse("2027-01-02T19:30:00Z"),
                "12-0007",
                "Momo",
                2,
                usd("16.00"),
                Optional.of("Mina R."),
                Optional.of("Asha K."),
                "Guest changed their mind")),
        List.of(
            new DaySales.Tips(
                Optional.of(UUID.randomUUID()),
                Optional.of("Mina R."),
                OrderChannel.TILL,
                usd("12.50"),
                Optional.of(usd("20.00"))),
            new DaySales.Tips(
                Optional.empty(),
                Optional.empty(),
                OrderChannel.WEBSITE,
                usd("6.00"),
                Optional.empty())),
        List.of(
            new DaySales.NotSent(
                Instant.parse("2027-01-02T20:10:00Z"),
                "FC-0042",
                usd("6.40"),
                usd("6.40"),
                Optional.of("Asha K."),
                "ITEM_NOT_FOUND")));
  }

  private static DaySales.Part part(int orders, String sales, String refunded) {
    return new DaySales.Part(orders, usd(sales), usd("100.00"), usd(refunded));
  }

  private static String print(DaySales sales) {
    return DaySalesPage.lines(
            sales,
            "Thai Garden",
            ZoneId.of("America/Chicago"),
            Locale.US,
            new ReceiptWriter(ReceiptCharset.ASCII, PrinterProfile.HSPOS_HS_C830ULWB))
        .stream()
        .map(ReceiptLine::text)
        .map(line -> line.replaceAll("^([=-])\\1+$", "$1"))
        .collect(Collectors.joining("\n"));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
