package dev.manish.dishpatch.shared.paging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

class PagingConfigurationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(PagingConfiguration.class);

  @Test
  void defaults_areFiftyAndOneHundred() {
    runner.run(context ->
        assertThat(context.getBean(PagingProperties.class))
            .isEqualTo(new PagingProperties(50, 100)));
  }

  @Test
  void properties_bindFromConfiguration() {
    runner
        .withPropertyValues("dishpatch.paging.default-size=20", "dishpatch.paging.max-size=40")
        .run(context ->
            assertThat(context.getBean(PagingProperties.class))
                .isEqualTo(new PagingProperties(20, 40)));
  }

  @Test
  void properties_defaultAboveMaximum_failsStartup() {
    runner
        .withPropertyValues("dishpatch.paging.default-size=200", "dishpatch.paging.max-size=100")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void properties_zeroSize_failsStartup() {
    runner
        .withPropertyValues("dishpatch.paging.max-size=0")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void addArgumentResolvers_registersPagingAndSorting() {
    List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();

    new PagingConfiguration(new PagingProperties(50, 100)).addArgumentResolvers(resolvers);

    assertThat(resolvers)
        .hasExactlyElementsOfTypes(
            PageRequestArgumentResolver.class, SortOrderArgumentResolver.class);
  }
}
