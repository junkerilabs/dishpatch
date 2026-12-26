package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationResponse.WindowResponse;
import dev.manish.dishpatch.location.application.CateringSettingsService.Terms;
import dev.manish.dishpatch.location.application.CateringSettingsService.Versioned;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/** The catering settings as staff and as guests read them (KAN-302). */
final class CateringResponses {

  private CateringResponses() {}

  private static List<WindowResponse> windows(Versioned settings) {
    return settings.hours().stream().map(WindowResponse::of).toList();
  }

  /**
   * What a location accepts as a catering order.
   *
   * @param enabled whether it takes catering orders
   * @param hours when it hands catering orders over, in local time
   * @param timeZone the IANA zone the hours are in
   * @param currency the ISO 4217 code of the amounts
   * @param minNoticeDays how many days before its date an order must be placed
   * @param daysAhead how many days ahead an order may be placed
   * @param preparationMinutes how long before its time the kitchen starts an order
   * @param minOrderAmount the smallest food subtotal
   * @param maxOrderAmount the largest food subtotal; absent for no limit
   * @param maxOrdersPerDay the most orders for one date; absent for no limit
   */
  @Schema(name = "CateringSettingsResponse")
  record SettingsResponse(
      boolean enabled,
      List<WindowResponse> hours,
      String timeZone,
      String currency,
      int minNoticeDays,
      int daysAhead,
      int preparationMinutes,
      BigDecimal minOrderAmount,
      BigDecimal maxOrderAmount,
      Integer maxOrdersPerDay) {

    static SettingsResponse of(Versioned settings) {
      var rules = settings.rules();
      return new SettingsResponse(
          rules.enabled(),
          windows(settings),
          settings.zone().getId(),
          settings.currency().getCurrencyCode(),
          rules.minNoticeDays(),
          rules.daysAhead(),
          rules.preparationMinutes(),
          rules.minOrderAmount(),
          rules.maxOrderAmount(),
          rules.maxOrdersPerDay());
    }
  }

  /**
   * What a guest needs to know to order catering.
   *
   * @param enabled whether the location takes catering orders now; {@code false} also while it
   *     cannot take the online payment they need
   * @param hours when it hands catering orders over, in local time
   * @param timeZone the IANA zone the hours are in
   * @param currency the ISO 4217 code of the amounts
   * @param minNoticeDays how many days before its date an order must be placed
   * @param daysAhead how many days ahead an order may be placed
   * @param minOrderAmount the smallest food subtotal
   * @param maxOrderAmount the largest food subtotal; absent for no limit
   */
  @Schema(name = "CateringTerms")
  record TermsResponse(
      boolean enabled,
      List<WindowResponse> hours,
      String timeZone,
      String currency,
      int minNoticeDays,
      int daysAhead,
      BigDecimal minOrderAmount,
      BigDecimal maxOrderAmount) {

    static TermsResponse of(Terms terms) {
      Versioned settings = terms.settings();
      var rules = settings.rules();
      return new TermsResponse(
          terms.offered(),
          windows(settings),
          settings.zone().getId(),
          settings.currency().getCurrencyCode(),
          rules.minNoticeDays(),
          rules.daysAhead(),
          rules.minOrderAmount(),
          rules.maxOrderAmount());
    }
  }
}
