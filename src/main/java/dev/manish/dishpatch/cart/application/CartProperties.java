package dev.manish.dishpatch.cart.application;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How much one cart holds.
 *
 * @param maxUnits the most units, over all lines, of an everyday order that a customer places
 *     themselves. Far above what a restaurant is asked for: a larger party orders catering or
 *     calls. Catering has limits of its own, and staff have none.
 */
@Validated
@ConfigurationProperties("dishpatch.cart")
public record CartProperties(@Min(1) @DefaultValue("500") int maxUnits) {}
