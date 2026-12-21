package dev.manish.dishpatch.shared.json;

import io.swagger.v3.oas.models.media.StringSchema;
import java.math.BigDecimal;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Configuration;

/**
 * Documents every {@link BigDecimal} in the API as a string, because {@link JsonConfiguration}
 * writes decimals as strings and reads them only from strings. Without this, springdoc calls them
 * numbers, and clients and the contract checks would expect the wrong type.
 */
@Configuration(proxyBeanMethods = false)
class DecimalSchemaConfiguration {

  static {
    SpringDocUtils.getConfig().replaceWithSchema(BigDecimal.class, new StringSchema());
  }
}
