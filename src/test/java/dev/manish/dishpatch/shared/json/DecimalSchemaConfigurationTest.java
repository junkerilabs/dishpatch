package dev.manish.dishpatch.shared.json;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Decimals are documented as the strings they are sent and read as. */
@WebMvcTest(
    controllers = DecimalSchemaConfigurationTest.PricesController.class,
    properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc(addFilters = false)
@Import({DecimalSchemaConfigurationTest.PricesController.class, DecimalSchemaConfiguration.class})
@ImportAutoConfiguration({
  SpringDocConfiguration.class,
  SpringDocConfigProperties.class,
  SwaggerUiConfigProperties.class,
  SpringDocWebMvcConfiguration.class
})
class DecimalSchemaConfigurationTest {

  private static final String PRICE = "$.components.schemas.Price.properties.";

  @Autowired private MockMvc mvc;

  record Price(
      BigDecimal plain,
      @DecimalMin("0") BigDecimal atLeastZero,
      @Schema(description = "What the item costs") BigDecimal described) {}

  @RestController
  static class PricesController {

    @PostMapping("/prices")
    Price echo(@Valid @RequestBody Price price) {
      return price;
    }
  }

  @Test
  void decimals_areDocumentedAsStrings_withoutNumberLimits() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath(PRICE + "plain.type").value("string"))
        .andExpect(jsonPath(PRICE + "atLeastZero.type").value("string"))
        .andExpect(jsonPath(PRICE + "atLeastZero.minimum").doesNotExist())
        .andExpect(jsonPath(PRICE + "described.type").value("string"))
        .andExpect(jsonPath(PRICE + "described.description").value("What the item costs"));
  }
}
