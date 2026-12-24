package dev.manish.dishpatch.inquiry;

/**
 * What a guest's message is about. The names are stored, so renaming one needs a migration.
 * Catering is missing on purpose: it has a form of its own (KAN-300).
 */
public enum ContactSubject {
  /** Anything a guest wants to know. */
  QUESTION("Question"),
  /** Something went wrong with an order. */
  ORDER_PROBLEM("Problem with an order"),
  /** What a guest thinks of the food or the service. */
  FEEDBACK("Feedback"),
  /** None of the others. */
  OTHER("Something else");

  private final String label;

  ContactSubject(String label) {
    this.label = label;
  }

  /**
   * The words the restaurant's email shows.
   *
   * @return the label
   */
  public String label() {
    return label;
  }
}
