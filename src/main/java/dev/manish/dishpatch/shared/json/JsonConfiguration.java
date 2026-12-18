package dev.manish.dishpatch.shared.json;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.module.SimpleModule;

/**
 * JSON conventions for the API that Spring Boot's {@code spring.jackson} properties cannot set.
 *
 * <p>Decimals are written as plain strings, never as JSON numbers or in exponent form, and are read
 * only from strings, so neither side loses precision. Instants are written in UTC with millisecond
 * precision. The rest of the conventions (unknown properties rejected, nulls left out, numbers
 * refused for enums) are in {@code application.yml}. ADR 0012 lists them all.
 */
@Configuration(proxyBeanMethods = false)
public class JsonConfiguration {

  /**
   * Applies the decimal and instant formats to the mapper that Spring Boot builds.
   *
   * @return a customizer that writes decimals as plain strings, reads them only from strings, and
   *     writes instants in UTC with millisecond precision
   */
  @Bean
  JsonMapperBuilderCustomizer apiJsonConventions() {
    return builder ->
        builder
            .withConfigOverride(
                BigDecimal.class,
                override -> override.setFormat(JsonFormat.Value.forShape(JsonFormat.Shape.STRING)))
            .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .addModule(
                new SimpleModule("dishpatch-json-conventions")
                    .addSerializer(Instant.class, new UtcInstantSerializer())
                    .addDeserializer(BigDecimal.class, new StringDecimalDeserializer()));
  }
}
