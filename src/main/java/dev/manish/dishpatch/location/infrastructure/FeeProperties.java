package dev.manish.dishpatch.location.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Platform switches for the fee-payer setting (KAN-228).
 *
 * @param customerPaysAllEnabled whether an operator may set a location to have the customer pay
 *     every fee (option 3). Off until a lawyer reviews the "online ordering fee" wording and
 *     disclosure (product owner, Dec 21). Turning it off again changes no location already on it.
 */
@Validated
@ConfigurationProperties("dishpatch.location.fees")
public record FeeProperties(@DefaultValue("false") boolean customerPaysAllEnabled) {}
