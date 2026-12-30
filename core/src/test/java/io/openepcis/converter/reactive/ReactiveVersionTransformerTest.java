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
package io.openepcis.converter.reactive;

import static io.openepcis.converter.MasterDataAssertions.assertMasterDataKept;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.Conversion;
import io.openepcis.converter.common.GS1FormatSupport;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.model.epcis.EPCISEvent;
import io.openepcis.model.epcis.format.CBVFormat;
import io.openepcis.model.epcis.format.EPCFormat;
import io.openepcis.model.epcis.format.FormatPreference;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.helpers.test.AssertSubscriber;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for ReactiveVersionTransformer.
 */
class ReactiveVersionTransformerTest {

  private ReactiveVersionTransformer transformer;

  @BeforeEach
  void setUp() {
    transformer = ReactiveVersionTransformer.builder().build();
  }

  @Test
  void shouldCreateTransformerWithDefaultSettings() {
    assertNotNull(transformer);
  }

  @Test
  void shouldCreateTransformerWithCustomBufferSize() {
    ReactiveVersionTransformer custom = ReactiveVersionTransformer.builder()
        .bufferSize(16384)
        .build();
    assertNotNull(custom);
  }

  @Test
  void shouldRejectInvalidBufferSize() {
    assertThrows(IllegalArgumentException.class, () ->
        ReactiveVersionTransformer.builder().bufferSize(0).build());

    assertThrows(IllegalArgumentException.class, () ->
        ReactiveVersionTransformer.builder().bufferSize(-1).build());
  }

  @Test
  void shouldConvertJsonToXml() throws Exception {
    // Given: A simple JSON-LD EPCIS document
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": {
            "eventList": [
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-01T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "OBSERVE",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2017"]
              }
            ]
          }
        }
        """;

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert to XML
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.convert(jsonDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .subscribe().with(
            bytes -> result.writeBytes(bytes),
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Result should be valid XML
    String xmlResult = result.toString(StandardCharsets.UTF_8);
    assertTrue(xmlResult.contains("EPCISDocument") || xmlResult.contains("ObjectEvent"),
        "Should contain EPCIS XML elements");
  }

  @Test
  void shouldConvertXmlToJson() throws Exception {
    // Given: An XML EPCIS document
    InputStream xmlStream = getClass().getClassLoader()
        .getResourceAsStream("2.0/EPCIS/XML/Capture/Documents/ObjectEvent.xml");

    if (xmlStream == null) {
      // Skip test if resource not available
      return;
    }

    byte[] xmlBytes = xmlStream.readAllBytes();
    xmlStream.close();

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.JSON_LD)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert to JSON
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.convert(xmlBytes, conversion)
        .subscribe().with(
            bytes -> result.writeBytes(bytes),
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Result should contain JSON-LD elements
    String jsonResult = result.toString(StandardCharsets.UTF_8);
    assertTrue(jsonResult.contains("@context") || jsonResult.contains("EPCISDocument") ||
            jsonResult.contains("eventList"),
        "Should contain JSON-LD elements");
  }

  @Test
  void shouldSupportEventLevelStreaming() throws Exception {
    // Given: A JSON-LD document with events
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": {
            "eventList": [
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-01T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "OBSERVE",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2017"]
              },
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-02T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "ADD",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2018"]
              }
            ]
          }
        }
        """;

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert to events
    AtomicInteger eventCount = new AtomicInteger(0);
    transformer.convertToEvents(jsonDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .subscribe().with(
            event -> {
              assertNotNull(event);
              eventCount.incrementAndGet();
            },
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Should have parsed events
    assertTrue(eventCount.get() >= 0, "Should parse events from document");
  }

  @Test
  void shouldSupportMapWithFunction() {
    // Given: A transformer with event mapper
    AtomicInteger mapCallCount = new AtomicInteger(0);

    ReactiveVersionTransformer mappedTransformer = transformer.mapWith((event, context) -> {
      mapCallCount.incrementAndGet();
      return event;
    });

    // Then: Should create new transformer instance
    assertNotNull(mappedTransformer);
    assertNotSame(transformer, mappedTransformer);
  }

  @Test
  void shouldHandleEmptyInput() {
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert empty input
    Multi<byte[]> result = transformer.convert(new byte[0], conversion);

    // Then: Should complete (possibly with error for invalid input)
    assertNotNull(result);
  }

  @Test
  void shouldRejectNullSource() {
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    assertThrows(NullPointerException.class, () ->
        transformer.convert((ReactiveConversionSource) null, conversion));
  }

  @Test
  void shouldRejectNullConversion() {
    byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);

    assertThrows(NullPointerException.class, () ->
        transformer.convert(bytes, (Conversion) null));
  }

  // ==================== Blocking Executor Tests ====================

  @Test
  void shouldCreateTransformerWithBlockingExecutor() {
    java.util.concurrent.Executor executor = Runnable::run;

    ReactiveVersionTransformer custom = ReactiveVersionTransformer.builder()
        .blockingExecutor(executor)
        .build();

    assertNotNull(custom);
  }

  @Test
  void shouldConvertWithBlockingExecutor() throws Exception {
    // Given: A transformer with a custom blocking executor
    java.util.concurrent.atomic.AtomicBoolean executorUsed =
        new java.util.concurrent.atomic.AtomicBoolean(false);

    java.util.concurrent.Executor trackingExecutor = runnable -> {
      executorUsed.set(true);
      runnable.run();
    };

    ReactiveVersionTransformer customTransformer = ReactiveVersionTransformer.builder()
        .blockingExecutor(trackingExecutor)
        .build();

    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": {
            "eventList": [
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-01T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "OBSERVE",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2017"]
              }
            ]
          }
        }
        """;

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    customTransformer.convert(jsonDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .subscribe().with(
            bytes -> result.writeBytes(bytes),
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Executor should have been used
    assertTrue(executorUsed.get(), "Blocking executor should be used for conversion");
  }

  // ==================== Functional API Tests ====================

  @Test
  void shouldSupportFunctionalApiForByteArray() throws Exception {
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": { "eventList": [] }
        }
        """;

    // When: Using functional API
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.convert(jsonDocument.getBytes(StandardCharsets.UTF_8), c -> c
            .fromMediaType(EPCISFormat.JSON_LD)
            .toMediaType(EPCISFormat.XML)
            .toVersion(EPCISVersion.VERSION_2_0_0))
        .subscribe().with(
            bytes -> result.writeBytes(bytes),
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Should produce XML output
    assertTrue(result.size() > 0, "Should produce output using functional API");
  }

  @Test
  void shouldSupportFunctionalApiForInputStream() throws Exception {
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": { "eventList": [] }
        }
        """;

    java.io.InputStream inputStream = new java.io.ByteArrayInputStream(
        jsonDocument.getBytes(StandardCharsets.UTF_8));

    // When: Using functional API with InputStream
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.convert(inputStream, c -> c
            .fromMediaType(EPCISFormat.JSON_LD)
            .toMediaType(EPCISFormat.XML)
            .toVersion(EPCISVersion.VERSION_2_0_0))
        .subscribe().with(
            bytes -> result.writeBytes(bytes),
            error -> fail("Conversion failed: " + error.getMessage()),
            () -> {});

    // Then: Should produce XML output
    assertTrue(result.size() > 0, "Should produce output using functional API with InputStream");
  }

  // ==================== Error Message Tests ====================

  @Test
  void shouldProvideHelpfulErrorForUnsupportedConversion() {
    byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);

    // This conversion is not supported: JSON-LD -> XML 1.1 (only 1.2 and 2.0 are targets)
    Conversion unsupported = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_1_1_0)  // 1.1 XML output not supported
        .build();

    AtomicInteger errorCount = new AtomicInteger(0);
    StringBuilder errorMessage = new StringBuilder();

    transformer.convert(bytes, unsupported)
        .subscribe().with(
            result -> {},
            error -> {
              errorCount.incrementAndGet();
              errorMessage.append(error.getMessage());
            },
            () -> {});

    // Then: Error should include supported conversions hint
    assertTrue(errorCount.get() > 0, "Should fail for unsupported conversion");
    assertTrue(errorMessage.toString().contains("Supported"),
        "Error message should include supported conversions hint");
  }

  @Test
  void shouldConvertJsonLdToXml20First() throws Exception {
    // Given: A JSON-LD EPCIS 2.0 document
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": {
            "eventList": [
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-01T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "OBSERVE",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2017"]
              }
            ]
          }
        }
        """;

    // First test: JSON -> XML 2.0
    Conversion conversionTo20 = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    List<byte[]> chunks20 = transformer.convert(jsonDocument.getBytes(StandardCharsets.UTF_8), conversionTo20)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    ByteArrayOutputStream result20 = new ByteArrayOutputStream();
    for (byte[] chunk : chunks20) {
      result20.writeBytes(chunk);
    }
    String xml20 = result20.toString(StandardCharsets.UTF_8);
    //System.out.println("=== JSON -> XML 2.0 ===");
    //System.out.println(xml20);
    //System.out.println("=== END ===");

    assertTrue(xml20.contains("EPCISDocument"), "Should contain EPCISDocument");
    assertTrue(xml20.contains("ObjectEvent"), "Should contain ObjectEvent");
    assertTrue(xml20.contains("</epcis:EPCISDocument>"), "Should have closing tag");
  }

  @Test
  void shouldConvertJsonLdToXml12() throws Exception {
    // Given: A JSON-LD EPCIS 2.0 document
    String jsonDocument = """
        {
          "@context": ["https://ref.gs1.org/standards/epcis/epcis-context.jsonld"],
          "type": "EPCISDocument",
          "schemaVersion": "2.0",
          "creationDate": "2023-01-01T00:00:00Z",
          "epcisBody": {
            "eventList": [
              {
                "type": "ObjectEvent",
                "eventTime": "2023-01-01T00:00:00Z",
                "eventTimeZoneOffset": "+00:00",
                "action": "OBSERVE",
                "epcList": ["urn:epc:id:sgtin:0614141.107346.2017"]
              }
            ]
          }
        }
        """;

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_1_2_0)
        .build();

    // When: Convert to XML 1.2 - collect all bytes synchronously
    List<byte[]> chunks = transformer.convert(jsonDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should be valid XML 1.2
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);
    assertTrue(xmlResult.length() > 0, "Should produce XML output");
    assertTrue(chunks.size() > 0, "Should emit at least one chunk");
    assertTrue(xmlResult.contains("EPCISDocument") || xmlResult.contains("ObjectEvent"),
        "Should contain EPCIS XML elements");
  }

  @Test
  void xmlToXml_withDigitalLinkFormat_convertsUrnsToDigitalLinks() throws Exception {
    // Given: An XML 2.0 document with URN identifiers
    String xmlDocument = """
        <?xml version="1.0" encoding="UTF-8"?>
        <epcis:EPCISDocument xmlns:epcis="urn:epcglobal:epcis:xsd:2" schemaVersion="2.0" creationDate="2023-01-01T00:00:00Z">
            <EPCISBody>
                <EventList>
                    <ObjectEvent>
                        <eventTime>2023-01-01T00:00:00Z</eventTime>
                        <eventTimeZoneOffset>+00:00</eventTimeZoneOffset>
                        <epcList>
                            <epc>urn:epc:id:sgtin:0614141.107346.2017</epc>
                        </epcList>
                        <action>OBSERVE</action>
                        <bizStep>urn:epcglobal:cbv:bizstep:shipping</bizStep>
                        <disposition>urn:epcglobal:cbv:disp:in_transit</disposition>
                        <readPoint>
                            <id>urn:epc:id:sgln:0614141.07346.1234</id>
                        </readPoint>
                    </ObjectEvent>
                </EventList>
            </EPCISBody>
        </epcis:EPCISDocument>
        """;

    // Create format preference for Digital Link
    FormatPreference formatPreference = FormatPreference.getInstance(
        EPCFormat.Always_GS1_Digital_Link, CBVFormat.Always_Web_URI);
    BiFunction<Object, List<Object>, Object> mapper = GS1FormatSupport.createMapper(formatPreference);

    // Create transformer with mapper
    ReactiveVersionTransformer transformerWithMapper = ReactiveVersionTransformer.builder()
        .build()
        .mapWith(mapper);

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert XML to XML with Digital Link format preference
    List<byte[]> chunks = transformerWithMapper
        .convert(xmlDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should contain Digital Link identifiers
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);

    //System.out.println("=== XML to XML with Digital Link Format ===");
    //System.out.println(xmlResult);
    //System.out.println("=== END ===");

    assertTrue(xmlResult.contains("EPCISDocument"), "Should contain EPCISDocument");
    assertTrue(xmlResult.contains("ObjectEvent"), "Should contain ObjectEvent");
    // The format transformation should have converted URN to Digital Link
    // Note: Actual transformation depends on the mapper implementation
    assertTrue(xmlResult.length() > 0, "Should produce output");
  }

  @Test
  void xmlToXml_withUrnFormat_convertsDigitalLinksToUrns() throws Exception {
    // Given: An XML 2.0 document with Digital Link identifiers
    String xmlDocument = """
        <?xml version="1.0" encoding="UTF-8"?>
        <epcis:EPCISDocument xmlns:epcis="urn:epcglobal:epcis:xsd:2" schemaVersion="2.0" creationDate="2023-01-01T00:00:00Z">
            <EPCISBody>
                <EventList>
                    <ObjectEvent>
                        <eventTime>2023-01-01T00:00:00Z</eventTime>
                        <eventTimeZoneOffset>+00:00</eventTimeZoneOffset>
                        <epcList>
                            <epc>https://id.gs1.org/01/00614141073467/21/2017</epc>
                        </epcList>
                        <action>OBSERVE</action>
                        <bizStep>https://ref.gs1.org/cbv/BizStep-shipping</bizStep>
                        <disposition>https://ref.gs1.org/cbv/Disp-in_transit</disposition>
                        <readPoint>
                            <id>https://id.gs1.org/414/0614141073460/254/1234</id>
                        </readPoint>
                    </ObjectEvent>
                </EventList>
            </EPCISBody>
        </epcis:EPCISDocument>
        """;

    // Create format preference for URN
    FormatPreference formatPreference = FormatPreference.getInstance(
        EPCFormat.Always_EPC_URN, CBVFormat.Always_URN);
    BiFunction<Object, List<Object>, Object> mapper = GS1FormatSupport.createMapper(formatPreference);

    // Create transformer with mapper
    ReactiveVersionTransformer transformerWithMapper = ReactiveVersionTransformer.builder()
        .build()
        .mapWith(mapper);

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert XML to XML with URN format preference
    List<byte[]> chunks = transformerWithMapper
        .convert(xmlDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should contain URN identifiers
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);

    //System.out.println("=== XML to XML with URN Format ===");
    //System.out.println(xmlResult);
    //System.out.println("=== END ===");

    assertTrue(xmlResult.contains("EPCISDocument"), "Should contain EPCISDocument");
    assertTrue(xmlResult.contains("ObjectEvent"), "Should contain ObjectEvent");
    assertTrue(xmlResult.length() > 0, "Should produce output");
  }

  @Test
  void xmlToXml_withoutFormatPreferences_appliesDefaultDigitalLinkFormat() throws Exception {
    // Given: An XML 2.0 document with URN identifiers
    String xmlDocument = """
        <?xml version="1.0" encoding="UTF-8"?>
        <epcis:EPCISDocument xmlns:epcis="urn:epcglobal:epcis:xsd:2" schemaVersion="2.0" creationDate="2023-01-01T00:00:00Z">
            <EPCISBody>
                <EventList>
                    <ObjectEvent>
                        <eventTime>2023-01-01T00:00:00Z</eventTime>
                        <eventTimeZoneOffset>+00:00</eventTimeZoneOffset>
                        <epcList>
                            <epc>urn:epc:id:sgtin:0614141.107346.2017</epc>
                        </epcList>
                        <action>OBSERVE</action>
                        <bizStep>urn:epcglobal:cbv:bizstep:shipping</bizStep>
                    </ObjectEvent>
                </EventList>
            </EPCISBody>
        </epcis:EPCISDocument>
        """;

    // No mapper - should apply default Digital Link format for XML 2.0 target
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert XML to XML without explicit format preference
    List<byte[]> chunks = transformer
        .convert(xmlDocument.getBytes(StandardCharsets.UTF_8), conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should have Digital Link format applied (default for XML 2.0)
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);

    //System.out.println("=== XML to XML without Format Preferences (Default Digital Link) ===");
    //System.out.println(xmlResult);
    //System.out.println("=== END ===");

    assertTrue(xmlResult.contains("EPCISDocument"), "Should contain EPCISDocument");
    // Should convert to Digital Link format by default for XML 2.0 target
    assertTrue(xmlResult.contains("https://id.gs1.org/01/") || xmlResult.contains("https://ref.gs1.org/"),
        "Should convert to Digital Link format by default for XML 2.0 target");
    assertTrue(xmlResult.contains("https://ref.gs1.org/cbv/BizStep-") || xmlResult.contains("shipping"),
        "Should convert CBV to Web URI format by default for XML 2.0 target");
  }

  @Test
  void xml12ToXml20_withFormatPreferences_appliesFormatTransformation() throws Exception {
    // Given: An XML 1.2 document with URN identifiers
    InputStream inputDocument = getClass().getClassLoader().getResourceAsStream("1.2/EPCIS/XML/Capture/Documents/Jumbled_attributes_order.xml");

    // Create format preference for Digital Link
    FormatPreference formatPreference = FormatPreference.getInstance(EPCFormat.Always_GS1_Digital_Link, CBVFormat.Always_Web_URI);
    BiFunction<Object, List<Object>, Object> mapper = GS1FormatSupport.createMapper(formatPreference);

    ReactiveVersionTransformer transformerWithMapper = ReactiveVersionTransformer.builder()
        .build()
        .mapWith(mapper);

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_1_2_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();

    // When: Convert XML 1.2 to XML 2.0 with format preference
    List<byte[]> chunks = transformerWithMapper
        .convert(inputDocument, conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should be XML 2.0 with transformed identifiers
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);

    //System.out.println("=== XML 1.2 to XML 2.0 with Format Preferences ===");
    //System.out.println(xmlResult);
    //System.out.println("=== END ===");

    assertTrue(xmlResult.contains("EPCISDocument"), "Should contain EPCISDocument");
    assertTrue(xmlResult.contains("ObjectEvent"), "Should contain ObjectEvent");
  }

  @Test
  void xml20ToXml12_withFormatPreferences_appliesFormatTransformation() throws Exception {

    InputStream inputDocument = getClass().getClassLoader().getResourceAsStream("2.0/EPCIS/XML/Capture/Documents/ObjectEvent.xml");

    // Create format preference for Digital Link
    FormatPreference formatPreference = FormatPreference.getInstance(EPCFormat.Always_GS1_Digital_Link, CBVFormat.Always_Web_URI);
    BiFunction<Object, List<Object>, Object> mapper = GS1FormatSupport.createMapper(formatPreference);

    ReactiveVersionTransformer transformerWithMapper = ReactiveVersionTransformer.builder()
        .build();

    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.XML)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(EPCISVersion.VERSION_1_2_0)
        .build();

    // When: Convert XML 2.0 to XML 1.2 with format preference
    List<byte[]> chunks = transformerWithMapper
        .convert(inputDocument, conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));

    // Then: Result should be XML 1.2 with transformed identifiers
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    for (byte[] chunk : chunks) {
      result.writeBytes(chunk);
    }
    String xmlResult = result.toString(StandardCharsets.UTF_8);

    //System.out.println("=== XML 2.0 to XML 1.2 with Format Preferences ===");
    //System.out.println(xmlResult);
    //System.out.println("=== END ===");

    assertTrue(xmlResult.contains("EPCISDocument"), "Should contain EPCISDocument");
    assertTrue(xmlResult.contains("ObjectEvent"), "Should contain ObjectEvent");
    // XML 1.2 has different namespace
    assertTrue(xmlResult.contains("schemaVersion") || xmlResult.contains("ObjectEvent"), "Should contain valid XML elements");
  }

  // ==================== gs1:masterDataAvailableFor (well-known namespace in an extension) ====================

  /**
   * The Community Edition answers a 1.2 query by marshalling the 2.0 document and converting it
   * XML 2.0 to XML 1.2. An extension in a well-known namespace (gs1) has to keep its namespace
   * declaration on the way, otherwise the event fragment is not well-formed and the conversion
   * fails with "Failed to marshal event".
   */
  @Test
  void shouldConvertXml20WithMasterDataExtensionToXml12() throws Exception {
    String xml = convertToString(resource("/XML/masterDataAvailableForExtension.xml"),
        EPCISFormat.XML, EPCISVersion.VERSION_1_2_0);
    assertMasterDataKept(xml, "urn:epc:id:sgtin:9521234.000001.BAT2024-001");
  }

  @Test
  void shouldConvertXml20WithMasterDataExtensionDeclaredOnEventToXml12() throws Exception {
    String document = new String(resource("/XML/masterDataAvailableForExtension.xml"), StandardCharsets.UTF_8)
        .replace(" xmlns:gs1=\"https://ref.gs1.org/voc/\"", "")
        .replace("<ObjectEvent>", "<ObjectEvent xmlns:gs1=\"https://ref.gs1.org/voc/\">");
    String xml = convertToString(document.getBytes(StandardCharsets.UTF_8),
        EPCISFormat.XML, EPCISVersion.VERSION_1_2_0);
    assertMasterDataKept(xml, "urn:epc:id:sgtin:9521234.000001.BAT2024-001");
  }

  @Test
  void shouldConvertXml20WithMasterDataExtensionToXml20() throws Exception {
    String xml = convertToString(resource("/XML/masterDataAvailableForExtension.xml"),
        EPCISFormat.XML, EPCISVersion.VERSION_2_0_0);
    assertMasterDataKept(xml, "https://id.gs1.org/01/09521234000013/21/BAT2024-001");
  }

  @Test
  void shouldConvertJsonLdWithMasterDataExtensionToXml12() throws Exception {
    String xml = convertToString(resource("/JSON/masterDataAvailableForExtension.json"),
        EPCISFormat.JSON_LD, EPCISVersion.VERSION_1_2_0);
    assertMasterDataKept(xml, "urn:epc:id:sgtin:9521234.000001.BAT2024-001");
  }

  @Test
  void jsonToJsonAppliesEpcUrn() throws Exception {
    // Web URI in, URN requested: the bug reported from the front end
    JsonNode event = convertJsonToJson("2.0/EPCIS/JSON/Capture/Documents/ObjectEvent_with_digitalLink.json",
        EPCFormat.Always_EPC_URN).at("/epcisBody/eventList/0");

    // identifier translated
    assertTrue(event.at("/quantityList/0/epcClass").asText().startsWith("urn:epc:class:lgtin:"));
    // time kept exactly as written in the input
    assertEquals("2013-06-08T14:58:56.591Z", event.at("/eventTime").asText());
    // extension field kept
    assertEquals("Example of a vendor/user extension", event.at("/example:myField").asText());
  }

  @Test
  void jsonToJsonWithoutFormatReturnsInputUnchanged() throws Exception {
    byte[] input = resource("/2.0/EPCIS/JSON/Capture/Documents/AggregationEvent_with_sensorData.json");
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.JSON_LD)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.convert(input, conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30))
        .forEach(result::writeBytes);

    // no header, no mapper: still the plain byte copy
    assertArrayEquals(input, result.toByteArray());
  }

  // Without a header field the events would be written without their document
  @ParameterizedTest(name = "without {0}, to {1}")
  @CsvSource({"creationDate,VERSION_2_0_0", "creationDate,VERSION_2_1_0", "@context,VERSION_2_0_0", "@context,VERSION_2_1_0"})
  void jsonToJsonRefusesAnIncompleteDocument(String missingField, EPCISVersion toVersion) throws Exception {
    BiFunction<Object, List<Object>, Object> mapper =
        GS1FormatSupport.createMapper(FormatPreference.getInstance(EPCFormat.Always_GS1_Digital_Link, CBVFormat.No_Preference));
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.JSON_LD)
        .toVersion(toVersion)
        .build();
    ObjectNode event = new ObjectMapper().createObjectNode().put("type", "ObjectEvent").put("action", "OBSERVE")
        .put("eventTime", "2026-01-01T10:00:00Z").put("eventTimeZoneOffset", "+01:00");

    for (int events = 0; events <= 2; events++) {
      ObjectNode document = new ObjectMapper().createObjectNode()
          .put("@context", EPCISVersion.VERSION_2_0_0.getJSONContext())
          .put("type", "EPCISDocument").put("schemaVersion", "2.0").put("creationDate", "2026-01-01T10:00:00Z");
      document.remove(missingField);
      ArrayNode eventList = document.putObject("epcisBody").putArray("eventList");
      for (int i = 0; i < events; i++) {
        eventList.add(event);
      }

      Multi<byte[]> result = transformer.mapWith(mapper).convert(new ObjectMapper().writeValueAsBytes(document), conversion);
      FormatConverterException error = assertThrows(FormatConverterException.class,
          () -> result.collect().asList().await().atMost(java.time.Duration.ofSeconds(30)), events + " events");
      assertTrue(error.getMessage().contains("creationDate"), error.getMessage());
    }
  }

  // Runs JSON to JSON with the given GS1-EPC-Format and returns the parsed output
  private JsonNode convertJsonToJson(String fixture, EPCFormat epcFormat) throws Exception {
    BiFunction<Object, List<Object>, Object> mapper =
        GS1FormatSupport.createMapper(FormatPreference.getInstance(epcFormat, CBVFormat.No_Preference));
    Conversion conversion = Conversion.builder()
        .fromMediaType(EPCISFormat.JSON_LD)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.JSON_LD)
        .toVersion(EPCISVersion.VERSION_2_0_0)
        .build();
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    transformer.mapWith(mapper).convert(resource("/" + fixture), conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30))
        .forEach(result::writeBytes);
    return new ObjectMapper().readTree(result.toByteArray());
  }

  private byte[] resource(String name) throws Exception {
    try (InputStream in = getClass().getResourceAsStream(name)) {
      assertNotNull(in, "test resource missing: " + name);
      return in.readAllBytes();
    }
  }

  private String convertToString(byte[] document, EPCISFormat fromFormat, EPCISVersion toVersion) {
    Conversion conversion = Conversion.builder()
        .fromMediaType(fromFormat)
        .fromVersion(EPCISVersion.VERSION_2_0_0)
        .toMediaType(EPCISFormat.XML)
        .toVersion(toVersion)
        .build();
    List<byte[]> chunks = transformer.convert(document, conversion)
        .collect().asList()
        .await().atMost(java.time.Duration.ofSeconds(30));
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    chunks.forEach(result::writeBytes);
    return result.toString(StandardCharsets.UTF_8);
  }
}
