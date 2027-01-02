package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.PayRate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** What people earn by the hour, in the bound tenant. */
public interface PayRateRepository extends Repository<PayRate, UUID> {

  /**
   * Saves a rate and writes it at once, so a second one from the same day fails here.
   *
   * @param rate the rate
   * @return the saved row
   */
  PayRate saveAndFlush(PayRate rate);

  /**
   * Every rate a person ever had, those that count no longer too.
   *
   * @param userId the person
   * @return the rates, the one that begins last first, and of one day the newest first
   */
  @BoundedResult("one person's raises and their corrections, each set by hand")
  List<PayRate> findByUserIdOrderByStartsOnDescSetAtDesc(UUID userId);

  /**
   * The rates of some people that count.
   *
   * @param userIds the people
   * @return the rates, the one that begins last first
   */
  @BoundedResult("the raises of one location's team, each set by hand")
  List<PayRate> findByUserIdInAndEndedAtIsNullOrderByStartsOnDesc(Collection<UUID> userIds);
}
