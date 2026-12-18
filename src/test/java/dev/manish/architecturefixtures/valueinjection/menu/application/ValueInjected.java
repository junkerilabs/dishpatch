package dev.manish.architecturefixtures.valueinjection.menu.application;

import org.springframework.beans.factory.annotation.Value;

public class ValueInjected {
  private final String region;

  public ValueInjected(@Value("${menu.region}") String region) {
    this.region = region;
  }

  public String region() {
    return region;
  }
}
