package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationEventPublisher;

class StaffDiscountsTest {

  private static final UUID LOCATION = UUID.randomUUID();

  private final LocationOrdering locations = mock(LocationOrdering.class);
  private final StaffDiscounts discounts =
      new StaffDiscounts(
          mock(OrderRepository.class),
          mock(OrderPricing.class),
          locations,
          mock(StaffApprovals.class),
          mock(RewardPricing.class),
          mock(ApplicationEventPublisher.class));

  @ParameterizedTest
  @CsvSource({
    // limit, discount before, food before, food now, wanted, kept
    "10, 0.50, 5.00, 50.00, 5.00, 5.00", // within the limit before and after
    "10, 5.00, 50.00, 5.00, 5.00, 0.50", // within it before, not after
    "10, 5.00, 50.00, 5.05, 5.00, 0.50", // rounded down
    "10, 2.50, 5.00, 15.00, 7.50, 2.50", // a manager agreed to 2.50
    "10, 2.50, 5.00, 50.00, 25.00, 5.00", // and staff may give more now
    "10, 2.50, 5.00, 3.00, 1.50, 1.50", // a percent of less
    "0, 2.50, 5.00, 15.00, 7.50, 2.50",
    "100, 5.00, 5.00, 15.00, 15.00, 15.00",
  })
  void kept_isWhatStaffMayGive_orWhatManagerAgreedTo(
      BigDecimal limit, String was, String foodBefore, String food, String wanted, String kept) {
    when(locations.staffDiscountLimit(any())).thenReturn(limit);

    Money most = discounts.most(LOCATION, usd(was), usd(foodBefore), usd(food));

    assertThat(new BigDecimal(wanted).min(most.amount())).isEqualTo(new BigDecimal(kept));
  }

  private static Money usd(String amount) {
    return new Money(new BigDecimal(amount), Currency.getInstance("USD"));
  }
}
