package dev.manish.dishpatch.shared.error;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the platform's error codes and builds the catalogue of every module's codes. */
@Configuration(proxyBeanMethods = false)
public class ErrorConfiguration {

  /**
   * The codes the platform itself returns.
   *
   * @return the platform codes
   */
  @Bean
  ErrorCodeSet platformErrorCodes() {
    return ErrorCodeSet.of(PlatformErrorCode.class);
  }

  /**
   * The catalogue, checked for duplicate or malformed codes when the application starts.
   *
   * @param sets every module's registered codes
   * @return the catalogue
   */
  @Bean
  ErrorCatalog errorCatalog(List<ErrorCodeSet> sets) {
    return new ErrorCatalog(sets);
  }
}
