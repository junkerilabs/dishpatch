package dev.manish.dishpatch.location.infrastructure;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds the fee-payer switches. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FeeProperties.class)
class FeeConfiguration {}
