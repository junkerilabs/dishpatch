package dev.manish.dishpatch.shared.time;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one clock services ask for the current time, so a test can hand them a fixed one instead.
 * Times are kept in UTC and shown in each location's own zone.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfiguration {

  /**
   * The system clock in UTC.
   *
   * @return the clock
   */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
