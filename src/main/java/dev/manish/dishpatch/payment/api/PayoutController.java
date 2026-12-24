package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.Payouts;
import dev.manish.dishpatch.payment.application.Payouts.MonthTotals;
import dev.manish.dishpatch.payment.application.Payouts.Overview;
import dev.manish.dishpatch.payment.application.Payouts.PayoutDetail;
import dev.manish.dishpatch.payment.application.Payouts.PayoutLine;
import dev.manish.dishpatch.payment.application.Payouts.PayoutList;
import dev.manish.dishpatch.payment.application.Payouts.PayoutParts;
import dev.manish.dishpatch.payment.application.Payouts.PayoutSummary;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutEntry;
import dev.manish.dishpatch.payment.domain.PayoutStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The payouts from a location's Stripe account to its bank (KAN-319), for the owner. Reading only:
 * no payout is started or changed here.
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}/payments")
@PreAuthorize("hasRole('OWNER')")
@ApiResponse(
    responseCode = "400",
    description = "The size, cursor or payout id is not valid",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "404",
    description = "There is no such location, or no such payout",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "422",
    description = "The location has no connected Stripe account",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "502",
    description = "Stripe did not answer",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
public class PayoutController {

  private static final int MAX_ID = 255;
  private static final String DEFAULT_SIZE = "10";
  private static final int MAX_SIZE = 10;

  private final Payouts payouts;

  /**
   * Creates the controller.
   *
   * @param payouts reads payouts from Stripe
   */
  public PayoutController(Payouts payouts) {
    this.payouts = payouts;
  }

  /**
   * The location's payouts, newest first.
   *
   * @param locationId the location
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most payouts on the page
   * @return one page
   */
  @GetMapping("/payouts")
  @Operation(
      operationId = "listPayouts",
      summary = "Page the payouts sent to a location's bank, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  public PayoutPageResponse listPayouts(
      @PathVariable UUID locationId,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = MAX_ID) String cursor,
      @Parameter(description = "The most payouts on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size) {
    PayoutList page = payouts.list(locationId, Optional.ofNullable(cursor), size);
    return new PayoutPageResponse(
        page.payouts().stream().map(PayoutSummaryResponse::of).toList(),
        page.hasMore() && !page.payouts().isEmpty()
            ? page.payouts().getLast().payout().id()
            : null);
  }

  /**
   * One payout with the orders inside it.
   *
   * @param locationId the location
   * @param payoutId Stripe's id for the payout
   * @return the payout, what adds up to it and its entries
   */
  @GetMapping("/payouts/{payoutId}")
  @Operation(
      operationId = "getPayout",
      summary = "Read one payout with the orders, refunds and fees inside it")
  @ApiResponse(responseCode = "200", description = "OK")
  public PayoutDetailResponse getPayout(
      @PathVariable UUID locationId, @PathVariable @Size(max = MAX_ID) String payoutId) {
    return PayoutDetailResponse.of(payouts.detail(locationId, payoutId));
  }

  /**
   * The next payout, the money Stripe still holds and this month's totals.
   *
   * @param locationId the location
   * @return the overview
   */
  @GetMapping("/overview")
  @Operation(
      operationId = "getPaymentOverview",
      summary = "Read a location's next payout, what is still processing and this month's totals")
  @ApiResponse(responseCode = "200", description = "OK")
  public PaymentOverviewResponse getPaymentOverview(@PathVariable UUID locationId) {
    return PaymentOverviewResponse.of(payouts.overview(locationId));
  }

  /**
   * One page of payouts.
   *
   * @param payouts the payouts, newest first
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record PayoutPageResponse(List<PayoutSummaryResponse> payouts, String nextCursor) {}

  /**
   * One payout in the list.
   *
   * @param payout the payout
   * @param parts what adds up to it; absent for a payout made by hand in Stripe, and for one with
   *     more entries than are read: 300 in the list, 1,000 for one payout
   */
  public record PayoutSummaryResponse(PayoutResponse payout, PayoutPartsResponse parts) {

    static PayoutSummaryResponse of(PayoutSummary summary) {
      return new PayoutSummaryResponse(
          PayoutResponse.of(summary.payout()),
          summary.parts().map(PayoutPartsResponse::of).orElse(null));
    }
  }

  /**
   * One payout.
   *
   * @param id Stripe's id for it
   * @param amount what reaches the bank
   * @param arrivalDate the day Stripe expects it at the bank
   * @param status where it stands
   * @param bank the bank it goes to; absent when Stripe does not say
   * @param failureReason why the bank refused it and what to do about it; absent otherwise
   */
  public record PayoutResponse(
      String id,
      Money amount,
      LocalDate arrivalDate,
      PayoutStatus status,
      PayoutBankResponse bank,
      String failureReason) {

    static PayoutResponse of(Payout payout) {
      return new PayoutResponse(
          payout.id(),
          payout.amount(),
          payout.arrivalDate(),
          payout.status(),
          payout.bank().map(bank -> new PayoutBankResponse(bank.name(), bank.last4())).orElse(null),
          payout.failure().orElse(null));
    }
  }

  /**
   * Where a payout goes.
   *
   * @param name the bank's name
   * @param last4 the last four digits of the account
   */
  public record PayoutBankResponse(String name, String last4) {}

  /**
   * One payout in full.
   *
   * @param payout the payout
   * @param parts what adds up to it; absent for a payout made by hand in Stripe, and for one with
   *     more than 1,000 entries
   * @param entries what is inside it, newest first, at most about 1,000; empty for a payout made by
   *     hand in Stripe
   */
  public record PayoutDetailResponse(
      PayoutResponse payout, PayoutPartsResponse parts, List<PayoutEntryResponse> entries) {

    static PayoutDetailResponse of(PayoutDetail detail) {
      return new PayoutDetailResponse(
          PayoutResponse.of(detail.summary().payout()),
          detail.summary().parts().map(PayoutPartsResponse::of).orElse(null),
          detail.lines().stream().map(PayoutEntryResponse::of).toList());
    }
  }

  /**
   * What adds up to a payout. Money taken is negative, so the amounts sum to the payout.
   *
   * @param payments how many card payments it holds
   * @param sales the card payments
   * @param refunds money given back to customers
   * @param disputes payments taken back by, or won back from, customers' banks
   * @param fees card processing and Dishpatch fees
   * @param other everything else, such as a correction by Stripe
   */
  public record PayoutPartsResponse(
      int payments, Money sales, Money refunds, Money disputes, Money fees, Money other) {

    static PayoutPartsResponse of(PayoutParts parts) {
      return new PayoutPartsResponse(
          parts.payments(),
          parts.sales(),
          parts.refunds(),
          parts.disputes(),
          parts.fees(),
          parts.other());
    }
  }

  /**
   * One entry inside a payout.
   *
   * @param id Stripe's id for it
   * @param kind what moved the money
   * @param orderId the order; absent for a fee, or a payment not taken through Dishpatch
   * @param orderNumber the number staff and the customer see; absent without an order
   * @param amount what it added before fees; negative when it took money
   * @param fee the fees taken from it; negative when fees came back
   * @param at when it happened
   */
  public record PayoutEntryResponse(
      String id,
      PayoutEntry.Kind kind,
      UUID orderId,
      String orderNumber,
      Money amount,
      Money fee,
      Instant at) {

    static PayoutEntryResponse of(PayoutLine line) {
      PayoutEntry entry = line.entry();
      return new PayoutEntryResponse(
          entry.id(),
          entry.kind(),
          line.orderId().orElse(null),
          line.orderNumber().orElse(null),
          entry.amount(),
          entry.fee(),
          entry.at());
    }
  }

  /**
   * A location's money at Stripe.
   *
   * @param nextPayout the next payout to arrive; absent when none is on its way
   * @param processing payments Stripe has not settled yet, one amount per currency
   * @param available settled money waiting for a payout, one amount per currency
   * @param month this month so far
   */
  public record PaymentOverviewResponse(
      PayoutResponse nextPayout,
      List<Money> processing,
      List<Money> available,
      MonthTotalsResponse month) {

    static PaymentOverviewResponse of(Overview overview) {
      MonthTotals month = overview.month();
      return new PaymentOverviewResponse(
          overview.nextPayout().map(PayoutResponse::of).orElse(null),
          overview.processing(),
          overview.available(),
          new MonthTotalsResponse(
              month.from(),
              month.payouts(),
              month.paidOut(),
              month.cardSales(),
              month.processingFees()));
    }
  }

  /**
   * A month so far, in the location's time zone and currency.
   *
   * @param from the first day
   * @param payouts how many payouts reached the bank
   * @param paidOut what they came to
   * @param cardSales what customers paid by card
   * @param processingFees what card processing cost, without Dishpatch's fee; a payment whose real
   *     fee is not known yet counts with its estimate
   */
  public record MonthTotalsResponse(
      LocalDate from, int payouts, Money paidOut, Money cardSales, Money processingFees) {}
}
