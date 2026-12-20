package dev.manish.dishpatch.notification.application;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings for the order emails (KAN-105).
 *
 * @param guestOrderUrl the web app page where a guest opens their order; a guest's confirmation
 *     links to it with {@code ?token=...}
 */
@Validated
@ConfigurationProperties("dishpatch.order-emails")
public record OrderEmailProperties(@NotNull URI guestOrderUrl) {}
