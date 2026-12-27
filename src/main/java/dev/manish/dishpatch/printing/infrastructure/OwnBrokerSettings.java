package dev.manish.dishpatch.printing.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * What restaurants' own printer brokers may be (KAN-210).
 *
 * @param allowUnsafe whether one may be reached without TLS or on a private network; only for local
 *     development and tests, and refused under the {@code prod} profile
 */
@Validated
@ConfigurationProperties("dishpatch.printing.own-brokers")
public record OwnBrokerSettings(@DefaultValue("false") boolean allowUnsafe) {}
