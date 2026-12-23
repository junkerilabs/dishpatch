package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Pull requests are analysed with sonar-project.properties (analysis.yml) and main with the sonar.*
 * properties in pom.xml, so both must give SonarCloud the same settings (KAN-268).
 */
class SonarPropertiesTest {

  /** Settings the Maven scanner takes from the build, so only the scanner file writes them. */
  private static final Set<String> FROM_THE_MAVEN_BUILD =
      Set.of(
          "sonar.sourceEncoding",
          "sonar.tests",
          "sonar.java.binaries",
          "sonar.java.test.binaries",
          "sonar.java.libraries",
          "sonar.java.test.libraries",
          "sonar.junit.reportPaths");

  @Test
  void scannerSettings_matchThePom() throws Exception {
    Map<String, String> pom = pomSonarProperties();
    Properties scanner = new Properties();
    try (Reader reader = Files.newBufferedReader(Path.of("sonar-project.properties"))) {
      scanner.load(reader);
    }

    assertThat(pom).isNotEmpty();
    // Both ways, so a setting added to only one of the two files is caught too. The scanner also
    // needs what the Maven scanner reads from the build itself, which the pom never names.
    assertThat(
            scanner.stringPropertyNames().stream()
                .filter(key -> !FROM_THE_MAVEN_BUILD.contains(key)))
        .containsExactlyInAnyOrderElementsOf(pom.keySet());
    pom.forEach((key, value) ->
        assertThat(scanner.getProperty(key))
            .as(key)
            .isEqualTo(value.replace("${project.build.directory}", "target")));
  }

  private static Map<String, String> pomSonarProperties() throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    Map<String, String> properties = new HashMap<>();
    try (InputStream pom = Files.newInputStream(Path.of("pom.xml"))) {
      Element root = factory.newDocumentBuilder().parse(pom).getDocumentElement();
      NodeList children = properties(root).getChildNodes();
      for (int i = 0; i < children.getLength(); i++) {
        Node child = children.item(i);
        if (child instanceof Element element && element.getTagName().startsWith("sonar.")) {
          properties.put(element.getTagName(), element.getTextContent().trim());
        }
      }
    }
    return properties;
  }

  private static Element properties(Element root) throws IOException {
    NodeList children = root.getChildNodes();
    for (int i = 0; i < children.getLength(); i++) {
      if (children.item(i) instanceof Element element
          && "properties".equals(element.getTagName())) {
        return element;
      }
    }
    throw new IOException("pom.xml has no properties section");
  }
}
