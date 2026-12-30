package dev.manish.dishpatch.shared.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Turns what a tool method returns into what the assistant reads. Every answer passes here. */
final class ToolAnswer {

  private static final JsonMapper JSON = JsonMapper.shared();

  private ToolAnswer() {}

  /**
   * The answer as plain JSON values.
   *
   * @param returned what the tool method returned, a record
   * @return the answer without the parts that have no value, which its schema calls optional, and
   *     without {@link PrivateDetails}
   */
  static Object of(Object returned) {
    JsonNode answer = JSON.valueToTree(returned);
    withoutNulls(answer);
    PrivateDetails.removeFrom(answer);
    return JSON.convertValue(answer, Object.class);
  }

  private static void withoutNulls(JsonNode node) {
    if (node.isObject()) {
      node.asObject().removeIf(JsonNode::isNull);
    }
    node.forEach(ToolAnswer::withoutNulls);
  }
}
