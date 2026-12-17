package dev.manish.dishpatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Entry point for the dishpatch service. */
@SpringBootApplication
public class DishpatchApplication {

  /**
   * Starts the application.
   *
   * @param args command-line arguments
   */
  public static void main(String[] args) {
    SpringApplication.run(DishpatchApplication.class, args);
  }
}
