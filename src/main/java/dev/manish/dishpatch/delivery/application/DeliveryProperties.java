package dev.manish.dishpatch.delivery.application;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How deliveries by a provider's drivers are watched.
 *
 * @param feeAlertMargin how much more than its guest paid a delivery may cost the restaurant, in
 *     the order's currency, before staff are told. The driver is booked either way, so food never
 *     waits for somebody to read it
 */
@Validated
@ConfigurationProperties("dishpatch.deliveries")
public record DeliveryProperties(
    @NotNull @PositiveOrZero @DefaultValue("5.00") BigDecimal feeAlertMargin) {}
