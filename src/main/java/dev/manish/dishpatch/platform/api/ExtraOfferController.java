package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraErrorCode;
import dev.manish.dishpatch.platform.domain.ExtraOffer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What each extra costs from now on, set by platform operators (KAN-412). */
@RestController
@RequestMapping("/api/v1/platform/extras")
@PreAuthorize("hasRole('OPERATOR')")
public class ExtraOfferController {

  private final Extras extras;

  ExtraOfferController(Extras extras) {
    this.extras = extras;
  }

  /**
   * What every extra costs.
   *
   * @return one offer for each extra
   */
  @GetMapping
  @Operation(operationId = "listExtraOffers", summary = "List what each extra costs")
  public List<ExtraResponses.OfferResponse> listExtraOffers() {
    return extras.offers().stream().map(ExtraResponses.OfferResponse::of).toList();
  }

  /**
   * What one extra costs.
   *
   * @param extra the extra
   * @return the offer with its {@code ETag}
   */
  @GetMapping("/{extra}")
  @Operation(operationId = "getExtraOffer", summary = "Get what an extra costs")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The version"))
  public ResponseEntity<ExtraResponses.OfferResponse> getExtraOffer(@PathVariable Extra extra) {
    return withVersion(extras.offer(extra));
  }

  /**
   * Changes what an extra costs a restaurant that adds it from now on.
   *
   * @param operator the operator's access token
   * @param extra the extra
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new price, setup fee and trial
   * @return the offer with its new {@code ETag}
   */
  @PutMapping("/{extra}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "updateExtraOffer",
      summary = "Change what an extra costs",
      description = "Restaurants that already have the extra keep the price they have.")
  @IfMatchResponses
  public ResponseEntity<ExtraResponses.OfferResponse> updateExtraOffer(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable Extra extra,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ExtraOfferRequest request) {
    return withVersion(
        extras.changeOffer(
            UUID.fromString(operator.getSubject()),
            extra,
            IfMatch.require(ifMatch),
            request.toTerms()));
  }

  private static ResponseEntity<ExtraResponses.OfferResponse> withVersion(ExtraOffer offer) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(offer.getVersion()).formattedTag())
        .body(ExtraResponses.OfferResponse.of(offer));
  }

  /**
   * What an extra is to cost.
   *
   * @param monthlyPrice the price of each month
   * @param setupFee what is paid once, when it is first turned on
   * @param currency the ISO 4217 code of both
   * @param trialDays how many days a free trial lasts unless the operator says otherwise
   */
  record ExtraOfferRequest(
      @Schema(type = "string", example = "149.00")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal monthlyPrice,
      @Schema(type = "string", example = "199.00")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal setupFee,
      @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
      @PositiveOrZero @Max(365) int trialDays) {

    ExtraOffer.Terms toTerms() {
      try {
        return new ExtraOffer.Terms(
            monthlyPrice, setupFee, Currency.getInstance(currency), trialDays);
      } catch (IllegalArgumentException e) {
        throw new DomainException(ExtraErrorCode.INVALID_EXTRA, e.getMessage());
      }
    }
  }
}
