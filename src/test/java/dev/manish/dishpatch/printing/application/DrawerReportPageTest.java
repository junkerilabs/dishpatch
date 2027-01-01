package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.printing.domain.PrinterProfile;
import dev.manish.dishpatch.printing.domain.ReceiptCharset;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DrawerReportPageTest {

  private static final Instant OPENED = Instant.parse("2026-12-20T15:00:00Z");
  private static final UUID ID = UUID.fromString("0198a1b2-0000-7000-8000-000000000001");

  /** A session that ended 1.30 short. */
  static DrawerReport closed() {
    return report(
        Optional.of(
            new DrawerReport.Closing(
                OPENED.plusSeconds(8 * 3600),
                UUID.randomUUID(),
                Optional.empty(),
                usd("115.00"),
                usd("-1.30"))),
        List.of(
            movement(DrawerMovementKind.PAY_IN, "20.00", "More change"),
            movement(DrawerMovementKind.PAY_OUT, "15.00", "Ice"),
            movement(DrawerMovementKind.NO_SALE, "0.00", "Changed a bill")),
        giftCards(0, 0));
  }

  @Test
  void closedSession_addsUpOnPaper() {
    assertThat(print(closed()))
        .isEqualToNormalizingWhitespace(
            """
            CASH DRAWER
            Thai Garden
            =
            Opened Dec 20, 9:00 AM
            Closed Dec 20, 5:00 PM
            -
            Opening cash $100.00
            Cash sales (2) $12.80
            Cash refunds (1) -$1.50
            Paid in $20.00
            Paid out -$15.00
            Expected $116.30
            Counted $115.00
            Difference -$1.30
            -
            Card (3) $45.50
            Tips in it $6.00
            Given back (1) -$4.25
            Grubhub (1) $18.00
            -
            Discounts (1) $2.00
            Cancelled orders (1) $6.40
            Opened without a sale 1
            -
            9:05 AM Paid in $20.00
            More change
            9:05 AM Paid out -$15.00
            Ice
            9:05 AM No sale
            Changed a bill
            =
            Session 0198a1b2
            """);
  }

  @Test
  void openSession_saysSo_andHasNoCount() {
    assertThat(print(report(Optional.empty(), List.of(), giftCards(0, 0))))
        .contains("still open", "$116.30")
        .doesNotContain("Counted", "Difference", "Paid in $20.00 More");
  }

  @Test
  void giftCards_showCashInTheDrawerAndWhatTheCardMachineTook() {
    assertThat(print(report(Optional.empty(), List.of(), giftCards(2, 1))))
        .containsSubsequence(
            "Cash refunds (1)",
            "Gift cards sold (2)",
            "$75.00",
            "Gift cards paid out (1)",
            "-$3.40",
            "Paid in",
            "Grubhub (1)",
            "Gift cards sold by card (2)",
            "$75.00",
            "Given back (1)",
            "-$3.40",
            "Discounts (1)");
  }

  private static DrawerReport.GiftCards giftCards(int sales, int payouts) {
    DrawerReport.GiftCardWay way =
        new DrawerReport.GiftCardWay(
            usd(sales == 0 ? "0.00" : "75.00"),
            sales,
            usd(payouts == 0 ? "0.00" : "3.40"),
            payouts);
    return new DrawerReport.GiftCards(way, way);
  }

  private static String print(DrawerReport report) {
    return DrawerReportPage.lines(
            report,
            "Thai Garden",
            ZoneId.of("America/Chicago"),
            Locale.US,
            new ReceiptWriter(ReceiptCharset.ASCII, PrinterProfile.HSPOS_HS_C830ULWB))
        .stream()
        .map(ReceiptLine::text)
        .map(line -> line.replaceAll("^([=-])\\1+$", "$1"))
        .collect(Collectors.joining("\n"));
  }

  private static DrawerReport report(
      Optional<DrawerReport.Closing> closing,
      List<DrawerReport.Movement> movements,
      DrawerReport.GiftCards giftCards) {
    return new DrawerReport(
        ID,
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        OPENED,
        closing,
        usd("100.00"),
        usd("12.80"),
        2,
        usd("1.50"),
        1,
        List.of(
            new DrawerReport.OtherWay(
                OrderTender.Type.CARD, usd("45.50"), 3, usd("6.00"), usd("4.25"), 1),
            new DrawerReport.OtherWay(
                OrderTender.Type.GRUBHUB, usd("18.00"), 1, usd("0.00"), usd("0.00"), 0)),
        usd("20.00"),
        usd("15.00"),
        1,
        usd("116.30"),
        usd("2.00"),
        1,
        usd("6.40"),
        1,
        movements,
        List.of(),
        Map.of(),
        giftCards);
  }

  private static DrawerReport.Movement movement(
      DrawerMovementKind kind, String amount, String reason) {
    return new DrawerReport.Movement(
        UUID.randomUUID(),
        kind,
        usd(amount),
        reason,
        UUID.randomUUID(),
        Optional.empty(),
        OPENED.plusSeconds(300));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
