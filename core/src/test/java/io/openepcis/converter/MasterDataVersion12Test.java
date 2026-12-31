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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The blocking {@link VersionTransformer} is what a REST service calls to turn its marshalled 2.0
 * document into EPCIS 1.2. An event extension in the well-known gs1 namespace must come out
 * well-formed and complete.
 */
class MasterDataVersion12Test {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("gs1:masterDataAvailableFor survives XML 2.0 to XML 1.2")
  void masterDataSurvivesXml20ToXml12() throws Exception {
    final String xml;
    try (InputStream in = getClass().getResourceAsStream("/XML/masterDataAvailableForExtension.xml")) {
      assertNotNull(in);
      try (InputStream converted =
          new VersionTransformer()
              .convert(
                  in,
                  Conversion.of(
                      EPCISFormat.XML,
                      EPCISVersion.VERSION_2_0_0,
                      EPCISFormat.XML,
                      EPCISVersion.VERSION_1_2_0))) {
        xml = new String(converted.readAllBytes(), StandardCharsets.UTF_8);
      }
    }

    assertTrue(xml.contains("urn:epcglobal:epcis:xsd:1"), xml);
    MasterDataAssertions.assertMasterDataKept(
        xml, "urn:epc:id:sgtin:9521234.000001.BAT2024-001");
  }

  // EPCIS 2.1 has the plain names, EPCIS 2.0 needs gs1: on the name, the inner names and the type
  private static final String NAMES_2_1 =
      """
      [{"id": "https://id.gs1.org/01/09521234000013/10/A", "type": "gs1:Product", "expirationDate": "2026-01-01",
        "regulatoryInformation": [{"type": ["gs1:RegulatoryInformation"], "regulatoryAct": "EU 2023/1542"}], "ex:colour": "red"}]""";
  private static final String NAMES_2_0 =
      """
      [{"id": "https://id.gs1.org/01/09521234000013/10/A", "type": "gs1:Product", "gs1:expirationDate": "2026-01-01",
        "gs1:regulatoryInformation": [{"type": ["gs1:RegulatoryInformation"], "gs1:regulatoryAct": "EU 2023/1542"}], "ex:colour": "red"}]""";

  @Test
  @DisplayName("masterDataAvailableFor has the names of the JSON version")
  void masterDataNamesFollowTheJsonVersion() throws Exception {
    final String plain = "masterDataAvailableFor";
    final String prefixed = "gs1:masterDataAvailableFor";
    assertJson(NAMES_2_0, toJson(jsonEvent("2.1", plain, NAMES_2_1), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0), prefixed, plain);
    assertJson(NAMES_2_1, toJson(jsonEvent("2.0", prefixed, NAMES_2_0), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_1_0), plain, prefixed);

    // A plain type is not known in 2.0
    assertJson("[{\"id\": \"https://example.com/1\", \"type\": \"gs1:Product\"}]",
        toJson(jsonEvent("2.1", plain, "[{\"id\": \"https://example.com/1\", \"type\": \"Product\"}]"), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0),
        prefixed, plain);

    // A link would be read as text in 2.0
    final String link = "\"https://id.gs1.org/01/09521234000013/10/A\"";
    assertJson("[{\"id\": " + link + "}]",
        toJson(jsonEvent("2.1", plain, "[" + link + "]"), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0), prefixed, plain);
  }

  @Test
  @DisplayName("gs1:masterDataAvailableFor of XML has the plain name in JSON 2.1")
  void masterDataOfXmlHasThePlainNameInJson21() throws Exception {
    final String xml;
    try (InputStream in = getClass().getResourceAsStream("/XML/masterDataAvailableForExtension.xml")) {
      xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    final JsonNode event = toJson(xml, EPCISFormat.XML, EPCISVersion.VERSION_2_1_0);
    assertFalse(event.has("gs1:masterDataAvailableFor"));
    assertEquals("DE", event.at("/masterDataAvailableFor/countryOfOrigin/countryCode").asText());
  }

  // The 2.0 context does not know the words of CBV 2.1, the 2.1 schema allows only the bare word
  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', textBlock = """
      bizStep               | "cleaning"                                       | "https://ref.gs1.org/cbv/BizStep-cleaning"
      disposition           | "held"                                           | "https://ref.gs1.org/cbv/Disp-held"
      persistentDisposition | {"set": ["held", "damaged"]}                     | {"set": ["https://ref.gs1.org/cbv/Disp-held", "damaged"]}
      bizTransactionList    | [{"type": "sto", "bizTransaction": "urn:x:1"}]   | [{"type": "https://ref.gs1.org/cbv/BTT-sto", "bizTransaction": "urn:x:1"}]
      sourceList            | [{"type": "location", "source": "urn:x:1"}]      | [{"type": "location", "source": "urn:x:1"}]
      """)
  void cbvWordsFollowTheJsonVersion(final String field, final String in21, final String in20) throws Exception {
    final JsonNode words21 = MAPPER.readTree(in21);
    final JsonNode words20 = MAPPER.readTree(in20);
    assertEquals(words20, toJson(jsonEvent("2.1", field, in21), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0).get(field));
    assertEquals(words21, toJson(jsonEvent("2.0", field, in20), EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_1_0).get(field));

    final String xml = toXml21(jsonEvent("2.1", field, in21));
    assertEquals(words20, toJson(xml, EPCISFormat.XML, EPCISVersion.VERSION_2_0_0).get(field));
    assertEquals(words21, toJson(xml, EPCISFormat.XML, EPCISVersion.VERSION_2_1_0).get(field));
  }

  // The 2.1 schema allows only the plain term, an own type is never changed
  @ParameterizedTest(name = "{0}")
  @CsvSource({
      "https://ref.gs1.org/voc/Temperature, Temperature",
      "gs1:Temperature, Temperature",
      "Temperature, Temperature",
      "ex:Smell, ex:Smell",
      "https://example.com/Smell, https://example.com/Smell"
  })
  void sensorTypeIsThePlainTermInJson21(final String type, final String in21) throws Exception {
    final String json = jsonEvent("2.0", "sensorElementList", "[{\"sensorReport\": [{\"type\": \"" + type + "\"}]}]");
    final String path = "/sensorElementList/0/sensorReport/0/type";
    assertEquals(in21, toJson(json, EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_1_0).at(path).asText());
    assertEquals(type, toJson(json, EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0).at(path).asText());
  }

  private static String toXml21(final String json) throws Exception {
    final Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD).toMediaType(EPCISFormat.XML).toVersion(EPCISVersion.VERSION_2_1_0).build();
    try (InputStream converted = new VersionTransformer()
        .convert(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), conversion)) {
      return new String(converted.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String jsonEvent(final String schemaVersion, final String name, final String masterData) {
    return """
        {"@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld", {"ex": "https://example.com/"}],
         "type": "EPCISDocument", "schemaVersion": "%s", "creationDate": "2026-01-01T10:00:00Z",
         "epcisBody": {"eventList": [{"type": "ObjectEvent", "eventTime": "2026-01-01T10:00:00Z",
           "eventTimeZoneOffset": "+01:00", "epcList": [], "action": "OBSERVE", "%s": %s}]}}"""
        .formatted(schemaVersion, name, masterData);
  }

  private static JsonNode toJson(final String document, final EPCISFormat from, final EPCISVersion toVersion) throws Exception {
    final Conversion conversion =
        Conversion.builder().fromMediaType(from).toMediaType(EPCISFormat.JSON_LD).toVersion(toVersion).build();
    try (InputStream converted = new VersionTransformer()
        .convert(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)), conversion)) {
      return MAPPER.readTree(converted).at("/epcisBody/eventList/0");
    }
  }

  private static void assertJson(final String expected, final JsonNode event, final String name, final String otherName) throws Exception {
    assertEquals(MAPPER.readTree(expected), event.get(name));
    assertFalse(event.has(otherName));
  }
}
