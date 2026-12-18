package dev.manish.dishpatch.shared.api;

import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

/**
 * Trims query, path and header parameters bound to strings, the same way JSON body strings are
 * trimmed. An empty value stays empty rather than becoming {@code null}.
 */
@ControllerAdvice
public class RequestParameterTrimming {

  /**
   * Registers the trimming editor for every controller.
   *
   * @param binder the binder of the current request
   */
  @InitBinder
  void trimStrings(WebDataBinder binder) {
    binder.registerCustomEditor(String.class, new StringTrimmerEditor(false));
  }
}
