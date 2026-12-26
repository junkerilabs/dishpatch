package dev.manish.dishpatch.shared.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * CSRF cookie settings (KAN-327).
 *
 * @param oldCookieName whether the token is also kept in a cookie under its old name, {@code
 *     XSRF-TOKEN}, for web apps that do not read {@code __Host-XSRF-TOKEN} yet
 */
@Validated
@ConfigurationProperties("dishpatch.security.csrf")
public record CsrfProperties(@DefaultValue("true") boolean oldCookieName) {}
