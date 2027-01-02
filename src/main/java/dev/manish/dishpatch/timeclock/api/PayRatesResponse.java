package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.PayRates.Pay;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What a person earns and earned.
 *
 * @param mayChange whether the caller may change it
 * @param seesPay whether the person sees what others earn: an owner, or a manager whom an owner
 *     allows it
 * @param rates every rate, the one that begins last first, those that count no longer too
 */
public record PayRatesResponse(boolean mayChange, boolean seesPay, List<PayRateResponse> rates) {

  static PayRatesResponse of(Pay pay) {
    return new PayRatesResponse(
        pay.mayChange(),
        pay.seesPay(),
        pay.rates().stream()
            .map(rate ->
                new PayRateResponse(
                    rate.getId(),
                    rate.getStartsOn(),
                    rate.getHourlyRate(),
                    pay.names().get(rate.getSetBy()),
                    rate.getSetAt(),
                    rate.getEndedBy().map(pay.names()::get).orElse(null),
                    rate.getEndedAt().orElse(null)))
            .toList());
  }

  /**
   * What a person earns an hour from a day on, until their next rate begins.
   *
   * @param id the rate
   * @param startsOn the first day it counts for
   * @param hourlyRate the amount for an hour, in the currency of where they work
   * @param setByName who set it
   * @param setAt when
   * @param endedByName who took it back or put another in its place; absent while it counts
   * @param endedAt when that was; absent while it counts
   */
  public record PayRateResponse(
      UUID id,
      LocalDate startsOn,
      BigDecimal hourlyRate,
      String setByName,
      Instant setAt,
      String endedByName,
      Instant endedAt) {}
}
