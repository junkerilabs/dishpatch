package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.PushSender;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/** The service that carries messages to phones, when one is configured (KAN-371). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PushSettings.class)
class PushConfiguration {

  /** Expo's push service, with {@code dishpatch.push.provider=expo}. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "dishpatch.push.provider", havingValue = "expo")
  @ImportHttpServices(group = "expo-push", types = ExpoPushClient.class)
  static class Expo {

    @Bean
    PushSender expoPushSender(ExpoPushClient client) {
      return new ExpoPushSender(client);
    }

    /** Signs each call when the Expo account asks for it. */
    @Bean
    RestClientHttpServiceGroupConfigurer expoPushAccess(PushSettings settings) {
      return groups ->
          groups
              .filterByName("expo-push")
              .forEachClient((group, client) -> {
                if (StringUtils.hasText(settings.accessToken())) {
                  client.defaultHeaders(headers -> headers.setBearerAuth(settings.accessToken()));
                }
              });
    }
  }
}
