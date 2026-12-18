package dev.manish.dishpatch.support.contract;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;

/**
 * Makes every auto-configured MockMvc check its {@code /api} responses against the committed
 * contract. It is listed for {@code @AutoConfigureMockMvc} in {@code
 * src/test/resources/META-INF/spring}, so {@code @WebMvcTest} and {@code @SpringBootTest} tests get
 * it without asking.
 */
@AutoConfiguration
public class ContractCheckAutoConfiguration {

  /**
   * Adds the contract check to every request the MockMvc instance performs.
   *
   * @return the customizer
   */
  @Bean
  MockMvcBuilderCustomizer apiContractCheck() {
    return builder -> builder.alwaysExpect(ApiContractAssertions.apiResponsesConformToContract());
  }
}
