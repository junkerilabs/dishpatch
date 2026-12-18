package dev.manish.architecturefixtures.valid.shared;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("shared")
public record ValidatedSettings(@Positive int pageSize) {}
