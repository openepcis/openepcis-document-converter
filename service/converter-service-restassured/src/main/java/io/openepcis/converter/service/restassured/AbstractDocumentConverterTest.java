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
package io.openepcis.converter.service.restassured;

import io.openepcis.model.rest.exception.EpcisProblemTypes;
import io.openepcis.model.rest.exception.RESTExceptionMessages;
import io.openepcis.resources.util.Commons;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
public abstract class AbstractDocumentConverterTest {

  private static String jsonConverterAPI_2_0;
  private static String xmlConverterAPI_2_0;
  private static String xmlConverterAPI_1_2;

  public abstract String url();

  @BeforeEach
  public void testApiEndpoint() {
    jsonConverterAPI_2_0 = url() + "/json/2.0";
    xmlConverterAPI_2_0 = url() + "/xml/2.0";
    xmlConverterAPI_1_2 = url() + "/xml/1.2";
  }

  // The version in the address is the version of the converted document
  @ParameterizedTest(name = "{0} document to {1}")
  @CsvSource({"XML,/json/2.0", "XML,/json/2.1", "JSON,/json/2.1", "JSON,/xml/2.1", "XML,/xml/2.1", "JSON,/xml/2.0", "JSON,/xml/1.2"})
  public void convertedDocumentHasTheVersionOfTheAddress(final String from, final String address) {
    final Response response = convert(from, address);

    Assertions.assertEquals(200, response.getStatusCode());
    final String version = address.replaceAll(".*/", "");
    final String written = address.startsWith("/json")
        ? response.jsonPath().getString("schemaVersion")
        : Commons.getXmlPath(response.getBody().asString()).getString("EPCISDocument.@schemaVersion");
    Assertions.assertEquals(version, written);
  }

  @ParameterizedTest(name = "{0} is not found")
  @ValueSource(strings = {"/json/1.2", "/json/2.0.1", "/json/3.0", "/xml/1.1", "/xml/2.1.0", "/xml/3.0", "/csv/2.0"})
  public void unknownVersionIsNotFound(final String address) {
    Assertions.assertEquals(404, convert("JSON", address).getStatusCode());
  }

  private Response convert(final String from, final String address) {
    final String file = "XML".equals(from) ? "XML/Capture/Documents/ObjectEvent.xml" : "JSON/Capture/Documents/ObjectEvent.json";
    return RestAssured.given()
        .contentType("XML".equals(from) ? ContentType.XML : ContentType.JSON)
        .body(Commons.getInputStream("2.0/EPCIS/" + file))
        .when()
        .post(url() + address);
  }

  /** REST Assured test cases for converting the XML to JSON/JSON-LD */

  // Invalid input content type
  @Test
  public void jsonConverterInvalidContentTypeTest() {
    final Response response =
        RestAssured.given()
            .accept(ContentType.JSON)
            .contentType(ContentType.TEXT)
            .body(Commons.getInputStream("2.0/EPCIS/XML/Capture/Documents/AggregationEvent.xml"))
            .when()
            .post(jsonConverterAPI_2_0);

    Assertions.assertEquals(415, response.getStatusCode());
    Assertions.assertEquals(
        RESTExceptionMessages.EPCIS_EXCEPTIONS + EpcisProblemTypes.UNSUPPORTED_MEDIA_TYPE_EXCEPTION,
        response.jsonPath().get("type"));
    Assertions.assertEquals(
        "The content-type header value did not match the value in @Consumes",
        response.jsonPath().get("detail"));
  }

  // Invalid request body value
  @Test
  public void jsonConverterInvalidRequestBodyTest() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(Commons.getInputStream("2.0/EPCIS/JSON/Capture/Documents/AggregationEvent.json"))
            .when()
            .post(jsonConverterAPI_2_0);
    Assertions.assertEquals(400, response.getStatusCode());
  }

  // Empty request body
  @Test
  public void jsonConverterEmptyRequestBodyTest() {
    // Use assertThrows to catch and verify the expected exception
    IllegalArgumentException exception =
        Assertions.assertThrows(
            IllegalArgumentException.class,
            () ->
                RestAssured.given()
                    .contentType(ContentType.XML)
                    .body(
                        Commons.getInputStream(
                            "2.0/EPCIS/XML/Capture/Documents/AggregationEvent1.xml"))
                    .when()
                    .post(jsonConverterAPI_2_0));

    // Verify the error message of the caught exception
    Assertions.assertEquals("body cannot be null", exception.getMessage());
  }

  // Valid request for converting to JSON/JSON-LD
  @Test
  public void jsonConverterValidRequestTest() throws IOException {
    final Response response =
        RestAssured.given()
            .accept(ContentType.JSON)
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream("2.0/EPCIS/XML/Capture/Documents/ObjectEvent.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(jsonConverterAPI_2_0);
    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/json;charset=UTF-8", response.getContentType());
    Assertions.assertEquals(2, (int) response.jsonPath().get("epcisBody.eventList.size()"));
  }

  // Valid request for converting to JSON/JSON-LD
  @Test
  public void jsonConverterValidRequest2Test() throws IOException {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream(
                        "2.0/EPCIS/XML/Capture/Documents/Combination_of_different_event.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(jsonConverterAPI_2_0);
    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/json;charset=UTF-8", response.getContentType());
    Assertions.assertEquals(6, (int) response.jsonPath().get("epcisBody.eventList.size()"));
  }

  /** REST Assured test cases for converting JSON/JSON-LD to 2.0 XML */

  // Invalid input content type
  @Test
  public void xmlConverterInvalidContentTypeTest() {
    final Response response =
        RestAssured.given()
            .accept(ContentType.JSON)
            .contentType(ContentType.TEXT)
            .body(Commons.getInputStream("2.0/EPCIS/JSON/Capture/Documents/AggregationEvent.json"))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(415, response.getStatusCode());
    Assertions.assertEquals(
        RESTExceptionMessages.EPCIS_EXCEPTIONS + EpcisProblemTypes.UNSUPPORTED_MEDIA_TYPE_EXCEPTION,
        response.jsonPath().get("type"));
    Assertions.assertEquals(
        "The content-type header value did not match the value in @Consumes",
        response.jsonPath().get("detail"));
  }

  // Empty request body
  @Test
  public void xmlConverterEmptyRequestBodyTest() {
    // Use assertThrows to catch and verify the expected exception
    IllegalArgumentException exception =
        Assertions.assertThrows(
            IllegalArgumentException.class,
            () ->
                RestAssured.given()
                    .contentType(ContentType.JSON)
                    .body(
                        Commons.getInputStream(
                            "2.0/EPCIS/JSON/Capture/Documents/AggregationEvent1.json"))
                    .when()
                    .post(xmlConverterAPI_2_0));

    // Verify the error message of the caught exception
    Assertions.assertEquals("body cannot be null", exception.getMessage());
  }

  // Valid request for converting JSON to XML 2.0
  @Test
  public void xmlConverterValidRequestTest() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(Commons.getInputStream("2.0/EPCIS/JSON/Capture/Documents/AggregationEvent.json"))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".AggregationEvent")
            .size());
  }

  // Valid request for converting JSON to XML 2.0
  @Test
  public void xmlConverterValidRequest2Test() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(
                Commons.getInputStream(
                    "2.0/EPCIS/JSON/Capture/Documents/Namespaces_at_different_level.json"))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        5,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
  }

  // Valid request for converting JSON to XML 2.0
  @Test
  public void xmlConverterValidRequest3Test() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(
                Commons.getInputStream(
                    "2.0/EPCIS/JSON/Capture/Documents/Combination_of_different_event.json"))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".TransformationEvent")
            .size());
    Assertions.assertEquals(
        2,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".AssociationEvent")
            .size());
  }

  /** REST Assured test cases for converting XML to 2.0 XML */
  @Test
  public void xmlConverterValidRequest4Test() throws Exception {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream("2.0/EPCIS/XML/Capture/Documents/AssociationEvent.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        2,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".AssociationEvent")
            .size());
  }

  @Test
  public void xmlConverterValidRequest5Test() throws Exception {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream("1.2/EPCIS/XML/Capture/Documents/ObjectEvent.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(xmlConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
  }

  /** REST Assured test cases for converting JSON/JSON-LD to 1.2 XML */

  // Invalid input content type
  @Test
  public void xmlConverter_1_2_InvalidContentTypeTest() {
    final Response response =
        RestAssured.given()
            .accept(ContentType.JSON)
            .contentType(ContentType.TEXT)
            .body(Commons.getInputStream("2.0/EPCIS/JSON/Capture/Documents/AggregationEvent.json"))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(415, response.getStatusCode());
    Assertions.assertEquals(
        RESTExceptionMessages.EPCIS_EXCEPTIONS + EpcisProblemTypes.UNSUPPORTED_MEDIA_TYPE_EXCEPTION,
        response.jsonPath().get("type"));
    Assertions.assertEquals(
        "The content-type header value did not match the value in @Consumes",
        response.jsonPath().get("detail"));
  }

  // Empty request body
  @Test
  public void xmlConverter_1_2_EmptyRequestBodyTest() {
    // Use assertThrows to catch and verify the expected exception
    IllegalArgumentException exception =
        Assertions.assertThrows(
            IllegalArgumentException.class,
            () ->
                RestAssured.given()
                    .contentType(ContentType.JSON)
                    .body(
                        Commons.getInputStream(
                            "2.0/EPCIS/JSON/Capture/Documents/AggregationEvent1.json"))
                    .when()
                    .post(xmlConverterAPI_2_0));

    // Verify the error message of the caught exception
    Assertions.assertEquals("body cannot be null", exception.getMessage());
  }

  // Valid request for converting JSON to XML 1.2
  @Test
  @Disabled
  public void xmlConverter_1_2_ValidRequestTest() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(
                Commons.getInputStream(
                    "2.0/EPCIS/JSON/Capture/Documents/Combination_of_different_event.json"))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(
                Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".extension.TransformationEvent")
            .size());
    Assertions.assertEquals(
        0,
        Commons.getXmlPath(responseBody)
            .getList(
                Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST
                    + ".extension.extension.AssociationEvent")
            .size());
  }

  @Test
  public void xmlConverter_1_2_ValidRequest2Test() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(
                Commons.getInputStream(
                    "2.0/EPCIS/JSON/Capture/Documents/Namespaces_at_different_level.json"))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        5,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
  }

  @Test
  @Disabled
  public void xmlConverter_1_2_ValidRequest3Test() {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body(Commons.getInputStream("2.0/EPCIS/JSON/Capture/Documents/AssociationEvent.json"))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        0,
        Commons.getXmlPath(responseBody)
            .getList(
                Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST
                    + ".extension.extension.AssociationEvent")
            .size());
  }

  /** REST Assured test cases for converting the XML to 1.2 XML */
  @Test
  @Disabled
  public void xmlConverter_1_2_ValidRequest4Test() throws Exception {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream("2.0/EPCIS/XML/Capture/Documents/AssociationEvent.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        0,
        Commons.getXmlPath(responseBody)
            .getList(
                Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST
                    + ".extension.extension.AssociationEvent")
            .size());
  }

  @Test
  public void xmlConverter_1_2_ValidRequest5Test() throws Exception {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .body(
                IOUtils.toString(
                    Commons.getInputStream("1.2/EPCIS/XML/Capture/Documents/ObjectEvent.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(xmlConverterAPI_1_2);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/xml;charset=UTF-8", response.getContentType());
    final String responseBody = response.getBody().asString();
    Assertions.assertEquals(
        1,
        Commons.getXmlPath(responseBody)
            .getList(Commons.EPCIS_EPCISDOCUMENT_EPCISBODY_EVENT_LIST + ".ObjectEvent")
            .size());
  }

  /**
   * Disabled Test for non-functional XML 1.2 -> JSON conversion with GS1-EPC-Format
   * Always_GS1_Digital_Link
   *
   * @throws Exception
   */
  @Test
  @Disabled
  public void xmlConverter_1_2_ValidRequestEPCFormatTest() throws Exception {
    final Response response =
        RestAssured.given()
            .contentType(ContentType.XML)
            .header("GS1-EPC-Format", "Always_GS1_Digital_Link")
            .body(
                IOUtils.toString(
                    Commons.getInputStream(
                        "1.2/EPCIS/XML/Capture/Documents/All_eventTypes_in_single_document.xml"),
                    StandardCharsets.UTF_8))
            .when()
            .post(jsonConverterAPI_2_0);

    Assertions.assertEquals(200, response.getStatusCode());
    Assertions.assertEquals("application/json;charset=UTF-8", response.getContentType());
    Assertions.assertEquals(
        1,
        response.getBody().jsonPath().getList("epcisBody.eventList", HashMap.class).stream()
            .filter(eventAsMap -> eventAsMap.get("type").equals("ObjectEvent"))
            .count());
  }
}
