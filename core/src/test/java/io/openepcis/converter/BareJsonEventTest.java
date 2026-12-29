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

import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.converter.reactive.ReactiveVersionTransformer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** A single JSON event without a document around it, converted to XML. */
class BareJsonEventTest {

  private static final int CONVERSIONS = 400;

  /** Every event has its own prefix, so a mix-up between two conversions is visible. */
  @ParameterizedTest(name = "to XML {0}")
  @ValueSource(strings = {"2.0", "1.2"})
  void parallelConversionsDoNotMixTheirPrefixes(final String version) throws Exception {
    final VersionTransformer transformer = new VersionTransformer();
    final ExecutorService callers = Executors.newFixedThreadPool(8);
    try {
      final List<Future<Document>> results = new ArrayList<>();
      for (int i = 0; i < CONVERSIONS; i++) {
        final byte[] event = event(i);
        results.add(callers.submit(() -> {
          try (InputStream xml = transformer.convert(new ByteArrayInputStream(event), toXml(version))) {
            return parse(xml);
          }
        }));
      }
      for (int i = 0; i < CONVERSIONS; i++) {
        final Element note = (Element) results.get(i).get().getElementsByTagNameNS("https://example.com/" + i, "note").item(0);
        assertEquals("ex" + i + ":note", note.getNodeName());
        assertEquals("Event " + i, note.getTextContent());
      }
    } finally {
      callers.shutdownNow();
    }
  }

  @Test
  void xml20IsTheEventAlone() throws Exception {
    try (InputStream xml = new VersionTransformer().convert(new ByteArrayInputStream(event(1)), toXml("2.0"))) {
      assertEquals("ObjectEvent", parse(xml).getDocumentElement().getNodeName());
    }
  }

  @Test
  void xml12IsADocumentInThe12Form() throws Exception {
    try (InputStream xml = new VersionTransformer().convert(new ByteArrayInputStream(event(1)), toXml("1.2"))) {
      assertDocument(parse(xml), "1", "urn:epc:id:sgtin:9521321.001234.1");
    }
  }

  @ParameterizedTest(name = "to XML {0}")
  @ValueSource(strings = {"2.0", "1.2"})
  void reactiveResultIsACompleteDocument(final String version) throws Exception {
    final Document xml = parse(new ByteArrayInputStream(convertReactive(event(1), version)));
    assertDocument(xml, version.substring(0, 1), "1.2".equals(version)
        ? "urn:epc:id:sgtin:9521321.001234.1" : "https://id.gs1.org/01/09521321012349/21/1");
  }

  @ParameterizedTest(name = "to XML {0}")
  @ValueSource(strings = {"2.0", "1.2"})
  void jsonWithoutAnEventIsRefused(final String version) {
    final byte[] json = "{\"name\": \"no event\"}".getBytes(StandardCharsets.UTF_8);
    assertThrows(FormatConverterException.class, () -> convertReactive(json, version));
  }

  private static void assertDocument(final Document xml, final String namespaceVersion, final String epc) {
    final Element root = xml.getDocumentElement();
    assertEquals("urn:epcglobal:epcis:xsd:" + namespaceVersion, root.getNamespaceURI());
    assertEquals("EPCISDocument", root.getLocalName());
    assertEquals("1".equals(namespaceVersion) ? "1.2" : "2.0", root.getAttribute("schemaVersion"));
    assertEquals(false, root.getAttribute("creationDate").isEmpty());
    assertEquals(1, xml.getElementsByTagName("ObjectEvent").getLength());
    assertEquals(epc, xml.getElementsByTagName("epc").item(0).getTextContent());
  }

  private static byte[] convertReactive(final byte[] json, final String version) {
    final ByteArrayOutputStream result = new ByteArrayOutputStream();
    ReactiveVersionTransformer.builder().build().convert(json, toXml(version))
        .subscribe().asIterable()
        .forEach(result::writeBytes);
    return result.toByteArray();
  }

  private static Conversion toXml(final String version) {
    return Conversion.of(EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0,
        EPCISFormat.XML, EPCISVersion.fromString(version).orElseThrow());
  }

  private static Document parse(final InputStream xml) throws Exception {
    final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    return factory.newDocumentBuilder().parse(xml);
  }

  private static byte[] event(final int number) {
    return """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld", {"ex%1$d": "https://example.com/%1$d"}],
          "type": "ObjectEvent",
          "eventTime": "2025-01-01T10:00:00Z",
          "eventTimeZoneOffset": "+01:00",
          "epcList": ["https://id.gs1.org/01/09521321012349/21/1"],
          "action": "OBSERVE",
          "ex%1$d:note": "Event %1$d"
        }
        """.formatted(number).getBytes(StandardCharsets.UTF_8);
  }
}
