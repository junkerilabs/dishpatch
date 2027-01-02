package dev.manish.dishpatch.order.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Limits on what customers order themselves, on the website or in an app. Amounts are in the
 * location's own currency.
 *
 * @param unpaidAutoAcceptMaxTotal an order paid in cash that comes to more waits for staff to
 *     accept it, also where orders are accepted automatically
 * @param unpaidAutoAcceptMaxUnits the same for an order of more units than this
 * @param maxTip the largest tip on an order whose food costs less; on a larger one a tip is at most
 *     what the food costs
 */
@Validated
@ConfigurationProperties("dishpatch.checkout")
public record CheckoutProperties(
    @NotNull @PositiveOrZero @DefaultValue("300") BigDecimal unpaidAutoAcceptMaxTotal,
    @Min(0) @DefaultValue("50") int unpaidAutoAcceptMaxUnits,
    @NotNull @PositiveOrZero @DefaultValue("100") BigDecimal maxTip) {}
