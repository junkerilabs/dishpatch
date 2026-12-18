package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;

class RequestBodyPropertiesTest {

  private static final String PREFIX = "dishpatch.http.request-body";

  @Test
  void nothingConfigured_defaultsTo100KbWithNoRoutes() {
    RequestBodyProperties properties = bind(Map.of());

    assertThat(properties.maxSize()).isEqualTo(DataSize.ofKilobytes(100));
    assertThat(properties.routes()).isEmpty();
  }

  @Test
  void routes_areBoundInOrder() {
    RequestBodyProperties properties =
        bind(
            Map.of(
                PREFIX + ".max-size", "10KB",
                PREFIX + ".routes[0].pattern", "/api/v1/webhooks/payments",
                PREFIX + ".routes[0].max-size", "512KB"));

    assertThat(properties.maxSize()).isEqualTo(DataSize.ofKilobytes(10));
    assertThat(properties.routes())
        .containsExactly(
            new RequestBodyProperties.Route(
                "/api/v1/webhooks/payments", DataSize.ofKilobytes(512)));
  }

  @Test
  void zeroLimit_isRefused() {
    assertThatThrownBy(() -> bind(Map.of(PREFIX + ".max-size", "0B")))
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessageContaining("max-size must be a positive size");
  }

  @Test
  void route_withBlankPatternOrNoLimit_isRefused() {
    assertThatThrownBy(() -> new RequestBodyProperties.Route(" ", DataSize.ofKilobytes(1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("pattern must not be blank");
    assertThatThrownBy(() -> new RequestBodyProperties.Route("/webhooks", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("routes[/webhooks].max-size");
  }

  @Test
  void routes_areCopied() {
    List<RequestBodyProperties.Route> routes = new java.util.ArrayList<>();
    RequestBodyProperties properties = new RequestBodyProperties(DataSize.ofKilobytes(1), routes);
    routes.add(new RequestBodyProperties.Route("/later", DataSize.ofKilobytes(1)));

    assertThat(properties.routes()).isEmpty();
  }

  private static RequestBodyProperties bind(Map<String, String> values) {
    return new Binder(new MapConfigurationPropertySource(values))
        .bindOrCreate(PREFIX, RequestBodyProperties.class);
  }
}
