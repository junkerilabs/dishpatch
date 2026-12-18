package dev.manish.dishpatch.shared.validation;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.module.SimpleModule;

/** Registers the trimming of strings read from JSON request bodies. */
@Configuration(proxyBeanMethods = false)
public class RequestInputConfiguration {

  /**
   * The Jackson module that trims request strings. Spring Boot adds every module bean to the JSON
   * mapper.
   *
   * @return the module
   */
  @Bean
  JacksonModule trimmingStringModule() {
    return new SimpleModule("trimming-strings")
        .addDeserializer(String.class, TrimmingStringDeserializer.INSTANCE);
  }
}
