/*
 * Copyright 2022-2026 benelog GmbH & Co. KG
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 */
package io.openepcis.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.exception.FormatConverterException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

/** Different spellings of the same XML document must convert to the same result. */
class XmlDocumentVariantsTest {

  private static final String EXTENSION_NAMESPACE = "https://example.com/x/";
  private static final String DECLARATION = " xmlns:x=\"" + EXTENSION_NAMESPACE + "\"";

  private ExecutorService executor;
  private VersionTransformer transformer;

  @BeforeEach
  void start() throws Exception {
    executor = Executors.newFixedThreadPool(4);
    transformer = new VersionTransformer(executor);
  }

  @AfterEach
  void stop() {
    executor.shutdownNow();
  }

  @ParameterizedTest(name = "XML {0}, document prefix ''{1}''")
  @CsvSource({"1.2,epcis", "1.2,ns1", "1.2,''", "2.0,epcis", "2.0,ns1", "2.0,''"})
  void documentPrefixDoesNotMatter(final String version, final String prefix) throws Exception {
    final String document = document(version, prefix, event(version, DECLARATION));

    final JsonNode event = json(document).at("/epcisBody/eventList/0");
    assertEquals(5, event.at("/quantityList/0/quantity").asInt());
    assertEquals("note", event.path("x:note").asText());

    final Document xml20 = xml(document, EPCISVersion.VERSION_2_0_0);
    assertEquals("ObjectEvent", parentOf(xml20, "quantityList"));

    final Document xml12 = xml(document, EPCISVersion.VERSION_1_2_0);
    assertEquals("extension", parentOf(xml12, "quantityList"));
  }

  @ParameterizedTest(name = "XML {0}, extension namespace declared on {1}")
  @CsvSource({
    "1.2,EPCISDocument", "1.2,EPCISBody", "1.2,EventList", "1.2,ObjectEvent", "1.2,x:note",
    "2.0,EPCISDocument", "2.0,EPCISBody", "2.0,EventList", "2.0,ObjectEvent", "2.0,x:note"
  })
  void extensionNamespaceMayBeDeclaredAnywhere(final String version, final String element)
      throws Exception {
    final String document =
        document(version, "ns1", event(version, ""))
            .replaceFirst(element + "(?=[ >])", element + DECLARATION);

    assertEquals("note", json(document).at("/epcisBody/eventList/0/x:note").asText());
    for (final EPCISVersion target :
        new EPCISVersion[] {EPCISVersion.VERSION_2_0_0, EPCISVersion.VERSION_1_2_0}) {
      assertEquals(
          1, xml(document, target).getElementsByTagNameNS(EXTENSION_NAMESPACE, "note").getLength());
    }
  }

  /** EPCIS 1.2 has eventID and errorDeclaration in baseExtension, 2.0 directly in the event. */
  @Test
  void eventIdAndErrorDeclarationOfVersion12AreLikeInVersion20() throws Exception {
    final String fields =
        "<eventID>urn:uuid:1</eventID><errorDeclaration><declarationTime>2025-01-02T10:00:00Z</declarationTime>"
            + "<reason>urn:epcglobal:cbv:er:incorrect_data</reason><correctiveEventIDs>"
            + "<correctiveEventID>urn:uuid:2</correctiveEventID></correctiveEventIDs>"
            + "<x:why>typo</x:why></errorDeclaration>";
    final String after = "</eventTimeZoneOffset>";
    final String document12 = document("1.2", "epcis",
        event("1.2", DECLARATION).replace(after, after + "<baseExtension>" + fields + "</baseExtension>"));
    final String document20 = document("2.0", "epcis",
        event("2.0", DECLARATION).replace(after, after + fields));

    final JsonNode event = json(document12).at("/epcisBody/eventList/0");
    assertEquals("urn:uuid:1", event.path("eventID").asText());
    assertEquals("incorrect_data", event.at("/errorDeclaration/reason").asText());
    assertEquals("urn:uuid:2", event.at("/errorDeclaration/correctiveEventIDs/0").asText());
    assertEquals(json(document20).at("/epcisBody/eventList"), json(document12).at("/epcisBody/eventList"));

    // the XSD expects them right after eventTimeZoneOffset
    final Document xml20 = xml(document12, EPCISVersion.VERSION_2_0_0);
    assertEquals("eventTimeZoneOffset", elementBefore(xml20, "eventID"));
    assertEquals("eventID", elementBefore(xml20, "errorDeclaration"));

    final Document xml12 = xml(document12, EPCISVersion.VERSION_1_2_0);
    assertEquals("baseExtension", parentOf(xml12, "eventID"));
    assertEquals("baseExtension", parentOf(xml12, "errorDeclaration"));
  }

  @ParameterizedTest(name = "starts with {0}")
  @ValueSource(strings = {"", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n", "\uFEFF", "<!-- a -->\n"})
  void bareEventWithoutVersionIsReadAsVersion20(final String start) throws Exception {
    final String event = start + event("2.0", DECLARATION);

    assertEquals(
        EPCISVersion.VERSION_2_0_0, transformer.versionDetector(new BufferedInputStream(input(event))));
    assertEquals("note", json(event).path("x:note").asText());
    assertEquals(
        "ObjectEvent", parentOf(xml(event, EPCISVersion.VERSION_2_0_0), "quantityList"));
    assertEquals("extension", parentOf(xml(event, EPCISVersion.VERSION_1_2_0), "quantityList"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "text",
        "<root/>",
        "<EPCISDocument><EPCISBody><EventList><ObjectEvent/></EventList></EPCISBody></EPCISDocument>",
        "<x:ObjectEvent xmlns:x=\"https://example.com/x/\"/>"
      })
  void otherInputWithoutVersionIsStillRefused(final String input) {
    final BufferedInputStream document = new BufferedInputStream(input(input));
    assertThrows(FormatConverterException.class, () -> transformer.versionDetector(document));
  }

  @Test
  void bareEventThatIsCutOffFails() {
    final String event = event("2.0", DECLARATION);
    final String cutOff = event.substring(0, event.length() / 2);
    assertThrows(IOException.class, () -> json(cutOff));
  }

  /** Not valid: events must not have a namespace. An error is better than a result without events. */
  @ParameterizedTest
  @ValueSource(strings = {"epcis", "ns1"})
  void namespaceOnAllElementsFails(final String prefix) {
    final String document =
        document("1.2", prefix, event("1.2", ""))
            .replaceAll("<(/?+)(?!" + prefix + ":|x:)", "<$1" + prefix + ":")
            .replaceFirst("schemaVersion", DECLARATION + " schemaVersion");
    assertThrows(
        IOException.class, () -> convert(document, EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0));
  }

  private static String event(final String version, final String declaration) {
    final String quantity =
        "<quantityList><quantityElement><epcClass>urn:epc:class:lgtin:9521321.012345.L1</epcClass>"
            + "<quantity>5</quantity></quantityElement></quantityList>";
    return "<ObjectEvent"
        + declaration
        + "><eventTime>2025-01-01T10:00:00Z</eventTime>"
        + "<eventTimeZoneOffset>+01:00</eventTimeZoneOffset><epcList/><action>OBSERVE</action>"
        + ("1.2".equals(version) ? "<extension>" + quantity + "</extension>" : quantity)
        + "<x:note>note</x:note></ObjectEvent>";
  }

  private static String document(final String version, final String prefix, final String event) {
    final String name = prefix.isEmpty() ? "EPCISDocument" : prefix + ":EPCISDocument";
    return "<"
        + name
        + (prefix.isEmpty() ? " xmlns" : " xmlns:" + prefix)
        + "=\"urn:epcglobal:epcis:xsd:"
        + ("1.2".equals(version) ? 1 : 2)
        + "\" schemaVersion=\""
        + version
        + "\" creationDate=\"2025-01-01T10:00:00Z\"><EPCISBody"
        + (prefix.isEmpty() ? " xmlns=\"\"" : "")
        + "><EventList>"
        + event
        + "</EventList></EPCISBody></"
        + name
        + ">";
  }

  private static String parentOf(final Document document, final String element) {
    return document.getElementsByTagName(element).item(0).getParentNode().getNodeName();
  }

  private static String elementBefore(final Document document, final String element) {
    Node node = document.getElementsByTagName(element).item(0).getPreviousSibling();
    while (node.getNodeType() != Node.ELEMENT_NODE) {
      node = node.getPreviousSibling();
    }
    return node.getNodeName();
  }

  private JsonNode json(final String document) throws IOException {
    return new ObjectMapper()
        .readTree(convert(document, EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0));
  }

  private Document xml(final String document, final EPCISVersion version) throws Exception {
    final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    return factory
        .newDocumentBuilder()
        .parse(new ByteArrayInputStream(convert(document, EPCISFormat.XML, version)));
  }

  private byte[] convert(final String document, final EPCISFormat format, final EPCISVersion version)
      throws IOException {
    try (InputStream converted =
        transformer.convert(
            input(document), b -> b.fromMediaType(EPCISFormat.XML).toMediaType(format).toVersion(version))) {
      return converted.readAllBytes();
    }
  }

  private static InputStream input(final String document) {
    return new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8));
  }
}
