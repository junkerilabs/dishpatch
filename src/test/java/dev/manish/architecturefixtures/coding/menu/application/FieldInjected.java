package dev.manish.architecturefixtures.coding.menu.application;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

public class FieldInjected {
  @Autowired private Environment environment;

  public Environment environment() {
    return environment;
  }
}
