package dev.manish.dishpatch.shared.seed;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/**
 * The demo seed (KAN-27), only with the {@code seed} profile. It makes the missing demo data on
 * startup and leaves the application running, so one command gives a local API to try:
 *
 * <pre>
 * DISHPATCH_SEED_PASSWORD=... ./mvnw spring-boot:run -Dspring-boot.run.profiles=local,seed
 * </pre>
 */
@Configuration(proxyBeanMethods = false)
@Profile(DemoSeedConfiguration.PROFILE)
@EnableConfigurationProperties(DemoSeedProperties.class)
public class DemoSeedConfiguration {

  /** The profile that seeds the demo data. */
  public static final String PROFILE = "seed";

  /**
   * Runs the steps.
   *
   * @param steps every module's step, sorted by {@code @Order}
   * @param environment tells whether the {@code prod} profile is on
   * @return the seeder
   */
  @Bean
  DemoSeeder demoSeeder(ObjectProvider<DemoSeedStep> steps, Environment environment) {
    return new DemoSeeder(steps.orderedStream().toList(), environment);
  }

  /**
   * Seeds once the application has started.
   *
   * @param seeder runs the steps
   * @return the runner
   */
  @Bean
  ApplicationRunner demoSeedRunner(DemoSeeder seeder) {
    return args -> seeder.seed();
  }
}
