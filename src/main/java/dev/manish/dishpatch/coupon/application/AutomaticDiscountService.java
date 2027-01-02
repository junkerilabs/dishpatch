package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.AppliedDiscounts.Applied;
import dev.manish.dishpatch.coupon.AutomaticDiscounts;
import dev.manish.dishpatch.coupon.domain.AutomaticDiscount;
import dev.manish.dishpatch.coupon.domain.AutomaticDiscountRules;
import dev.manish.dishpatch.coupon.domain.RunningDiscount;
import dev.manish.dishpatch.coupon.infrastructure.AutomaticDiscountRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds the discounts an order may get and works them out with {@link AutomaticDiscountRules}. */
@Service
public class AutomaticDiscountService implements AutomaticDiscounts {

  private final AutomaticDiscountRepository discounts;

  /**
   * Creates the service.
   *
   * @param discounts reads the discounts
   */
  public AutomaticDiscountService(AutomaticDiscountRepository discounts) {
    this.discounts = discounts;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean anyAt(UUID locationId, boolean till) {
    return discounts.findByArchivedAtIsNull().stream()
        .anyMatch(discount -> discount.isFor(locationId, till));
  }

  @Override
  @Transactional(readOnly = true)
  public AppliedDiscounts on(DiscountedOrder order) {
    List<RunningDiscount> running = new ArrayList<>();
    for (AutomaticDiscount discount : discounts.findByArchivedAtIsNull()) {
      if (discount.isFor(order.locationId(), order.till())) {
        running.add(
            new RunningDiscount(discount.getId(), discount.draft().name(), discount.offer(), null));
      }
    }
    running.addAll(changedSince(order.given()));
    return AutomaticDiscountRules.best(running, order.lines(), order.zone());
  }

  /** What the order got and is not given like that any more. */
  private List<RunningDiscount> changedSince(List<Applied> given) {
    if (given.isEmpty()) {
      return List.of();
    }
    Map<UUID, AutomaticDiscount> now =
        discounts.findByIdIn(given.stream().map(Applied::id).toList()).stream()
            .collect(Collectors.toMap(AutomaticDiscount::getId, Function.identity()));
    return given.stream()
        .filter(applied -> now.containsKey(applied.id()))
        .flatMap(applied -> {
          Optional<Instant> until = now.get(applied.id()).endOf(applied.offer());
          return until
              .map(end -> new RunningDiscount(applied.id(), applied.name(), applied.offer(), end))
              .stream();
        })
        .toList();
  }
}
