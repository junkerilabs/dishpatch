package dev.manish.dishpatch.shared.web;

import io.swagger.v3.oas.models.media.StringSchema;
import java.util.stream.Stream;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Completes the OpenAPI document that springdoc builds from the controllers. */
@Configuration(proxyBeanMethods = false)
class ApiDocsConfiguration {

  /**
   * Documents every response header that names no type as a string. OpenAPI requires a type, and an
   * {@code @Header} annotation without a schema leaves it out. A header of another type, such as
   * {@code Retry-After}, names its own schema and keeps it.
   *
   * @return the customizer springdoc applies to the finished document
   */
  @Bean
  OpenApiCustomizer typedResponseHeaders() {
    return api ->
        Stream.ofNullable(api.getPaths())
            .flatMap(paths -> paths.values().stream())
            .flatMap(path -> path.readOperations().stream())
            .flatMap(operation -> Stream.ofNullable(operation.getResponses()))
            .flatMap(responses -> responses.values().stream())
            .flatMap(response -> Stream.ofNullable(response.getHeaders()))
            .flatMap(headers -> headers.values().stream())
            .filter(header -> header.get$ref() == null)
            .filter(header -> header.getSchema() == null && header.getContent() == null)
            .forEach(header -> header.setSchema(new StringSchema()));
  }
}
