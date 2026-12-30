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

import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.VersionTransformer;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.resources.util.Commons;
import jakarta.xml.bind.JAXBException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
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
  @CsvSource({"2.0,VERSION_2_0_0", "2.0.1,VERSION_2_0_1", "2.1,VERSION_2_1_0", "2.1.0,VERSION_2_1_0"})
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

  private EPCISVersion detect(final String document) throws IOException {
    return versionTransformer.versionDetector(
        new BufferedInputStream(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8))));
  }
}
