package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * How an order was paid at tills, as a receipt says it.
 *
 * @param tenders what tills took and gave back, oldest first
 * @param due what is still to be paid after the parts that were; zero for nothing
 * @param giveBack what guests paid more than the order comes to; zero for nothing
 */
public record TillMoney(List<OrderTender> tenders, Money due, Money giveBack) {

  /** Copies the tenders. */
  public TillMoney {
    tenders = List.copyOf(tenders);
    Objects.requireNonNull(due, "due");
    Objects.requireNonNull(giveBack, "giveBack");
  }

  /**
   * The payments that still count: money that went back because the guest paid another way, or
   * because the order came to less, is taken off.
   *
   * @return each payment with what is left of it, refunds aside
   */
  public List<Paid> paid() {
    return tenders.stream()
        .filter(tender -> tender.kind() == OrderTender.Kind.PAYMENT)
        .map(payment -> new Paid(payment, payment.amount().minus(differences(payment))))
        .filter(paid -> paid.amount().amount().signum() > 0)
        .toList();
  }

  /**
   * One payment that still counts.
   *
   * @param paymentId the payment
   * @return the payment with what is left of it, or empty when nothing is
   */
  public Optional<Paid> paid(UUID paymentId) {
    return paid().stream().filter(paid -> paid.tender().id().equals(paymentId)).findFirst();
  }

  private Money differences(OrderTender payment) {
    return tenders.stream()
        .filter(tender ->
            tender.difference() && tender.paymentId().filter(payment.id()::equals).isPresent())
        .map(OrderTender::amount)
        .reduce(Money.zero(payment.amount().currency()), Money::plus);
  }

  /**
   * A payment that counts.
   *
   * @param tender the payment
   * @param amount what it pays of the order, with the tip
   */
  public record Paid(OrderTender tender, Money amount) {

    /**
     * What the payment was made with, in words for a receipt.
     *
     * @return such as {@code Cash}, {@code Card 4242} or the name of the location's own way to pay
     */
    public String words() {
      String way =
          switch (tender.type()) {
            case CASH -> "Cash";
            case CARD -> "Card";
            case GRUBHUB -> "Grubhub";
            case DOORDASH -> "DoorDash";
            case UBER_EATS -> "Uber Eats";
            case CUSTOM_TENDER -> tender.tenderName().orElse("Other");
          };
      return tender.type() == OrderTender.Type.CARD
          ? tender.reference().map(reference -> "%s %s".formatted(way, reference)).orElse(way)
          : way;
    }
  }
}
