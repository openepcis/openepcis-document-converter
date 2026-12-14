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
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.validation.json.JsonSchemaValidator;
import io.openepcis.validation.model.ValidationError;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/**
 * GS1's own EPCIS 2.0 XML examples (github.com/gs1/EPCIS, commit 6f71468, valid against the 2.0
 * XSD) must convert to JSON-LD that the EPCIS 2.0.1 JSON schema accepts, because the capture
 * service converts captured XML this way and then validates every event against that schema.
 */
class Gs1ExampleXmlToJsonConformanceTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final JsonSchemaValidator SCHEMA_VALIDATOR =
      new JsonSchemaValidator(MAPPER, JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7));

  private static String toJson(final String resource) throws Exception {
    try (InputStream in = Gs1ExampleXmlToJsonConformanceTest.class.getResourceAsStream(resource)) {
      assertNotNull(in, resource);
      try (InputStream converted =
          new VersionTransformer()
              .convert(
                  in,
                  Conversion.builder()
                      .fromMediaType(EPCISFormat.XML)
                      .toMediaType(EPCISFormat.JSON_LD)
                      .toVersion(EPCISVersion.VERSION_2_0_0)
                      .build())) {
        return new String(converted.readAllBytes(), StandardCharsets.UTF_8);
      }
    }
  }

  private static List<ValidationError> schemaErrors(final String json) throws Exception {
    return SCHEMA_VALIDATOR
        .validateAgainstCaptureSchema(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)))
        .collect()
        .asList()
        .await()
        .indefinitely();
  }

  private static List<JsonNode> events(final String json) throws Exception {
    final List<JsonNode> events = new ArrayList<>();
    MAPPER.readTree(json).path("epcisBody").path("eventList").forEach(events::add);
    assertFalse(events.isEmpty(), json);
    return events;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/XML/gs1-examples/WithExtension/AggregationEvent.xml",
        "/XML/gs1-examples/WithExtension/AssociationEvent.xml",
        "/XML/gs1-examples/WithExtension/ObjectEvent.xml",
        "/XML/gs1-examples/WithExtension/TransactionEvent.xml",
        "/XML/gs1-examples/WithExtension/TransformationEvent.xml"
      })
  void convertedGs1ExampleIsValidEpcis201Json(final String resource) throws Exception {
    final String json = toJson(resource);
    final List<ValidationError> errors = schemaErrors(json);
    assertTrue(errors.isEmpty(), () -> errors + "\n" + json);
  }

  /**
   * Event 9 has two sensor reports with only an exception. EPCIS 2.0.1 section 7.3.7.1.2 allows
   * that (exception is required when type is absent), but the 2.0.1 JSON schema requires type.
   * The converter must not invent a type, so these two are the only errors left.
   */
  @Test
  void sensorDataExamplesFailOnlyOnTheSchemaRequiringType() throws Exception {
    final String json = toJson("/XML/gs1-examples/WithSensorData/SensorDataExamples.xml");
    final List<ValidationError> errors = schemaErrors(json);
    assertEquals(2, errors.size(), () -> errors + "\n" + json);
    for (ValidationError error : errors) {
      assertEquals("required", error.getType(), errors::toString);
      assertTrue(
          error.getLocation().startsWith("$.epcisBody.eventList[8].sensorElementList[0].sensorReport["),
          errors::toString);
    }
  }

  /** Prefixed attributes on sensorMetadata and sensorReport keep the prefix the document declares. */
  @Test
  void sensorAttributesKeepTheirDeclaredPrefix() throws Exception {
    final String json = toJson("/XML/gs1-examples/WithExtension/TransformationEvent.xml");
    final JsonNode element = events(json).get(0).path("sensorElementList").get(0);
    assertEquals("someText", element.path("sensorMetadata").path("example:someFurtherMetaData").asText(), json);
    assertEquals("123", element.path("sensorReport").get(0).path("example:cv").asText(), json);
    assertFalse(json.contains("\"epcis:"), json);
  }

  @Test
  void extensionWrapperIsFlattenedOntoTheEvent() throws Exception {
    final String json = toJson("/XML/gs1-examples/WithExtension/AggregationEvent.xml");
    final JsonNode event = events(json).get(0);
    assertFalse(event.has("extension"), json);
    // The user element inside <extension> moves onto the event, keeping its name and content.
    assertEquals(
        "3",
        event.path("example:extension").path("moreExtensions").path("futureExtension")
            .path("tag3").asText(),
        json);
    // A user element that sat on the event already stays where it was.
    assertEquals("Example of a vendor/user extension", event.path("example:myField").asText(), json);
  }

  @Test
  void gs1SensorTypeIsWrittenAsCurie() throws Exception {
    final String json = toJson("/XML/gs1-examples/WithSensorData/SensorDataExamples.xml");
    final List<String> types = new ArrayList<>();
    for (JsonNode event : events(json)) {
      for (JsonNode element : event.path("sensorElementList")) {
        for (JsonNode report : element.path("sensorReport")) {
          if (report.has("type")) {
            types.add(report.get("type").asText());
          }
        }
      }
    }
    assertFalse(types.isEmpty(), json);
    assertTrue(types.contains("Temperature"), () -> types + "\n" + json);
    assertTrue(types.stream().noneMatch(t -> t.contains("gs1.org/voc/")), () -> types.toString());
  }

  @Test
  void legacyGs1VocUriBecomesCurieAndOtherTypesStay() throws Exception {
    final String xml =
        """
        <epcis:EPCISDocument xmlns:epcis="urn:epcglobal:epcis:xsd:2" xmlns:example="https://ns.example.com/epcis"
            schemaVersion="2.0" creationDate="2024-01-01T00:00:00Z">
          <EPCISBody><EventList><ObjectEvent>
            <eventTime>2024-01-01T00:00:00Z</eventTime>
            <eventTimeZoneOffset>+00:00</eventTimeZoneOffset>
            <epcList><epc>urn:epc:id:sgtin:0614141.107346.2017</epc></epcList>
            <action>OBSERVE</action>
            <sensorElementList><sensorElement>
              <sensorReport type="https://gs1.org/voc/Temperature" value="1.0" uom="CEL"/>
              <sensorReport type="http://www.gs1.org/voc/Pressure" value="1.0" uom="BAR"/>
              <sensorReport type="https://ref.gs1.org/voc/Speed" value="1.0" uom="KMH"/>
              <sensorReport type="example:Abc" value="1.0"/>
              <sensorReport type="https://example.org/types/Def" value="1.0"/>
              <sensorReport type="gs1:Temperature" exception="https://gs1.org/voc/ALARM_CONDITION"/>
            </sensorElement></sensorElementList>
          </ObjectEvent></EventList></EPCISBody>
        </epcis:EPCISDocument>
        """;
    final String json;
    try (InputStream converted =
        new VersionTransformer()
            .convert(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                Conversion.builder()
                    .fromMediaType(EPCISFormat.XML)
                    .toMediaType(EPCISFormat.JSON_LD)
                    .toVersion(EPCISVersion.VERSION_2_0_0)
                    .build())) {
      json = new String(converted.readAllBytes(), StandardCharsets.UTF_8);
    }
    final JsonNode reports = events(json).get(0).path("sensorElementList").get(0).path("sensorReport");
    final List<String> types = new ArrayList<>();
    reports.forEach(r -> types.add(r.path("type").asText()));
    assertEquals(
        List.of(
            "Temperature",
            "Pressure",
            "Speed",
            "example:Abc",
            "https://example.org/types/Def",
            "Temperature"),
        types,
        json);
    assertEquals("gs1:ALARM_CONDITION", reports.get(5).path("exception").asText(), json);
    final List<ValidationError> errors = schemaErrors(json);
    assertTrue(errors.isEmpty(), () -> errors + "\n" + json);
  }
}
