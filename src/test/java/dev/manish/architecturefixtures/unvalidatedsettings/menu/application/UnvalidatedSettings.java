package dev.manish.architecturefixtures.unvalidatedsettings.menu.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("menu")
public record UnvalidatedSettings(int pageSize) {}
