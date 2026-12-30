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
package com.io.openepcis.version;

import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.Conversion;
import io.openepcis.converter.VersionTransformer;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.resources.util.Commons;
import jakarta.xml.bind.JAXBException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class VersionDetectorTest {
  private static final String XML =
      "<epcis:EPCISDocument xmlns:epcis=\"urn:epcglobal:epcis:xsd:2\" schemaVersion=\"%s\"/>";
  private static final String JSON = "{\"type\": \"EPCISDocument\", \"schemaVersion\": \"%s\"}";

  private final VersionTransformer versionTransformer;

  public VersionDetectorTest() throws JAXBException {
    versionTransformer = new VersionTransformer();
  }

  @Test
  void testJSON_2_0_0() throws IOException {
    final EPCISVersion version =
        versionTransformer.versionDetector(
            new BufferedInputStream(
                Commons.getInputStream(
                    "2.0/EPCIS/JSON/Capture/Documents/Combination_of_different_event.json")));
    Assertions.assertEquals(EPCISVersion.VERSION_2_0_0, version);
  }

  @Test
  void testXML_2_0_0() throws IOException {
    final EPCISVersion version =
        versionTransformer.versionDetector(
            new BufferedInputStream(
                Commons.getInputStream(
                    "2.0/EPCIS/XML/Capture/Documents/Combination_of_different_event.xml")));
    Assertions.assertEquals(EPCISVersion.VERSION_2_0_0, version);
  }

  @Test
  void testJSON_bare_event_without_schemaVersion() throws IOException {
    final EPCISVersion version =
            versionTransformer.versionDetector(
                    new BufferedInputStream(
                            Commons.getInputStream("2.0/EPCIS/JSON/Capture/Events/AggregationEvent.json")));
    Assertions.assertEquals(EPCISVersion.VERSION_2_0_0, version);
  }

  @Test
  void testXML_1_2_0() throws IOException {
    final EPCISVersion version =
        versionTransformer.versionDetector(
            new BufferedInputStream(
                Commons.getInputStream("1.2/EPCIS/XML/Capture/Documents/ObjectEvent.xml")));
    Assertions.assertEquals(EPCISVersion.VERSION_1_2_0, version);
  }

  @ParameterizedTest(name = "XML schemaVersion {0}")
  @CsvSource({"1.2,VERSION_1_2_0", "2.0,VERSION_2_0_0", "2.1,VERSION_2_1_0"})
  void xmlSchemaVersion(final String schemaVersion, final EPCISVersion expected) throws IOException {
    Assertions.assertEquals(expected, detect(XML.formatted(schemaVersion)));
  }

  @ParameterizedTest(name = "JSON schemaVersion {0}")
  @CsvSource({"2.0,VERSION_2_0_0", "2.1,VERSION_2_1_0"})
  void jsonSchemaVersion(final String schemaVersion, final EPCISVersion expected) throws IOException {
    Assertions.assertEquals(expected, detect(JSON.formatted(schemaVersion)));
  }

  // The XSD types schemaVersion as a decimal number, so 2.0.1 and 2.1.0 are not valid in XML
  @ParameterizedTest(name = "XML schemaVersion {0} is not supported")
  @ValueSource(strings = {"2.0.1", "2.1.0", "3.0"})
  void unsupportedXmlSchemaVersion(final String schemaVersion) {
    final String xml = XML.formatted(schemaVersion);
    final FormatConverterException error = Assertions.assertThrows(FormatConverterException.class, () -> detect(xml));
    Assertions.assertTrue(error.getMessage().contains("unsupported EPCIS document version " + schemaVersion));
  }

  @ParameterizedTest(name = "JSON schemaVersion {0} is not supported")
  @ValueSource(strings = {"1.2", "2.0.1", "2.0a", "2.1.0", "3.0"})
  void unsupportedJsonSchemaVersion(final String schemaVersion) {
    assertRefused(JSON.formatted(schemaVersion), "unsupported EPCIS document version " + schemaVersion);
  }

  @ParameterizedTest(name = "{0} without schemaVersion")
  @ValueSource(strings = {"EPCISDocument", "EPCISQueryDocument"})
  void documentWithoutSchemaVersion(final String type) {
    assertRefused("{\"type\": \"" + type + "\", \"epcisBody\": {}}", "Unable to detect EPCIS schemaVersion");
    assertRefused("<epcis:" + type + " xmlns:epcis=\"urn:epcglobal:epcis:xsd:2\"/>", "Unable to detect EPCIS schemaVersion");
  }

  @ParameterizedTest(name = "{0} without document")
  @ValueSource(strings = {"{\"action\": \"OBSERVE\", \"type\": \"ObjectEvent\"}", "[{\"type\": \"ObjectEvent\"}]", "<ObjectEvent/>"})
  void eventWithoutDocumentIsReadAsLiveVersion(final String event) throws IOException {
    Assertions.assertEquals(EPCISVersion.DEFAULT.getDocumentVersion(), detect(event).getDocumentVersion());
  }

  @Test
  void onlySchemaVersionOfTheJsonDocumentCounts() throws IOException {
    final String document =
        "{\"ex:schemaVersion\": \"9.9\", \"epcisBody\": {\"schemaVersion\": \"9.8\"}, \"schemaVersion\": \"2.1\"}";
    Assertions.assertEquals(EPCISVersion.VERSION_2_1_0, detect(document));
  }

  @ParameterizedTest(name = "broken JSON: {0}")
  @ValueSource(strings = {"{", "{\"type\": \"EPCISDocument\", oops", "{\"epcisBody\": {\"eventList\": [{}"})
  void brokenJsonIsRefused(final String document) {
    assertRefused(document, "the JSON is not valid");
  }

  @Test
  void schemaVersionAfterTheFirstMegabyteIsRefused() {
    assertRefused("{\"type\": \"EPCISDocument\", \"ex:text\": \"" + "a".repeat(1_100_000) + "\", \"schemaVersion\": \"2.0\"}",
        "no schemaVersion in the first 1 MB");
  }

  // The detection and both ways to convert must refuse the document
  private void assertRefused(final String document, final String message) {
    final byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
    final Conversion conversion = Conversion.builder()
        .fromMediaType(document.startsWith("<") ? EPCISFormat.XML : EPCISFormat.JSON_LD)
        .toMediaType(EPCISFormat.JSON_LD)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();
    for (final Executable call : List.<Executable>of(
        () -> detect(document),
        () -> versionTransformer.convert(new ByteArrayInputStream(bytes), conversion),
        () -> versionTransformer.convertReactive(new ByteArrayInputStream(bytes), conversion))) {
      final FormatConverterException error = Assertions.assertThrows(FormatConverterException.class, call);
      Assertions.assertTrue(error.getMessage().contains(message), error.getMessage());
    }
  }

  private EPCISVersion detect(final String document) throws IOException {
    return versionTransformer.versionDetector(
        new BufferedInputStream(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8))));
  }
}
