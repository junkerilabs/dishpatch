package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.platform.infrastructure.ExtraEventRepository;
import dev.manish.dishpatch.platform.infrastructure.ExtraOfferRepository;
import dev.manish.dishpatch.platform.infrastructure.ExtraSubscriptionRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the extras restaurants pay for (KAN-412). */
@Configuration(proxyBeanMethods = false)
class ExtrasConfiguration {

  /**
   * The till, the kitchen screen and the customer app, as paid extras.
   *
   * @param offers what each extra costs
   * @param subscriptions the extras restaurants have
   * @param history the changes made to them
   * @param jdbc checks that a location exists
   * @param names the operators who made the changes
   * @param audit where audit events are published
   * @param branding the platform's name
   * @return the use cases
   */
  @Bean
  Extras extras(
      ExtraOfferRepository offers,
      ExtraSubscriptionRepository subscriptions,
      ExtraEventRepository history,
      TenantJdbc jdbc,
      AccountNames names,
      ApplicationEventPublisher audit,
      Branding branding) {
    return new Extras(
        offers, subscriptions, history, jdbc, names, audit, branding, Clock.systemUTC());
  }
}
