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

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import io.openepcis.constants.EPCIS;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.exception.FormatConverterException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.commons.io.input.BoundedInputStream;

public class AttributePreScanUtil {

    private static final String SCHEMA_VERSION_REGEX = "schemaVersion\"?'?\\s*[=:]\\s*([\"'])?([^\"']*)[\"?'?]";
    private static final Pattern EPCIS_BODY_PATTERN = Pattern.compile("\"epcisBody\"\\s*:");
    private static final Pattern SCHEMA_VERSION_PATTERN = Pattern.compile(SCHEMA_VERSION_REGEX);
    private static final int READ_LIMIT = 1000000;
    private static final int FORMAT_SNIFF_LIMIT = 64; // bytes to inspect for bare event for format/version detection
    private static final int ROOT_ELEMENT_LIMIT = 64 * 1024; // bytes in which the XML root element must start
    private static final JsonFactory JSON_FACTORY = new JsonFactory().disable(JsonParser.Feature.AUTO_CLOSE_SOURCE);
    private static final XMLInputFactory XML_INPUT_FACTORY = XMLInputFactory.newInstance();

    static {
        XML_INPUT_FACTORY.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        XML_INPUT_FACTORY.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    }

    /**
     * Detect the schema version for the provided document by reading schemaVersion
     **/
    public static String scanSchemaVersion(final BufferedInputStream input) throws IOException {
        input.mark(READ_LIMIT);
        try {
            final StringBuilder sb = new StringBuilder();
            final byte[] buffer = new byte[1024];
            int len = -1;
            int bytesReceived = 0;
            Matcher matcher = SCHEMA_VERSION_PATTERN.matcher(sb.toString());
            while (!matcher.find(0) && bytesReceived < READ_LIMIT && (len = input.read(buffer)) != -1) {
                sb.append(new String(buffer, 0, len, StandardCharsets.UTF_8));
                bytesReceived += len;
                matcher = SCHEMA_VERSION_PATTERN.matcher(sb.toString());
            }
            if (matcher.find(0)) {
                return matcher.group(2);
            }
            return "";
        } finally {
            input.reset();
        }
    }

    /**
     * Read the schemaVersion of a JSON document from its own field, never from a custom field such as ex:schemaVersion.
     *
     * @return the schemaVersion, the live EPCIS version for events without a document, or "" for a document without it
     */
    public static String scanJsonSchemaVersion(final BufferedInputStream input) throws IOException {
        input.mark(READ_LIMIT);
        try (JsonParser parser = JSON_FACTORY.createParser(BoundedInputStream.builder().setInputStream(input).setMaxCount(READ_LIMIT).get())) {
            if (parser.nextToken() == JsonToken.START_ARRAY) {
                return EPCISVersion.DEFAULT.getDocumentVersion();
            }
            String type = "";
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                final String field = parser.currentName();
                parser.nextToken();
                if (EPCIS.SCHEMA_VERSION.equals(field)) {
                    return parser.getText();
                }
                if (EPCIS.TYPE.equals(field)) {
                    type = parser.getText();
                }
                parser.skipChildren();
            }
            return EPCIS.EPCIS_EVENT_TYPES.contains(type) ? EPCISVersion.DEFAULT.getDocumentVersion() : "";
        } catch (JsonProcessingException e) {
            throw new FormatConverterException("Unable to detect EPCIS schemaVersion, the JSON is not valid or has no schemaVersion in the first 1 MB: " + e.getOriginalMessage(), e);
        } finally {
            input.reset();
        }
    }

    /**
     * Detect if the document is bare event or EPCIS document by checking if epcisBody is present.
     * Used for converting the bare JSON EPCIS event to XML
     */
    public static boolean hasEpcisBody(final BufferedInputStream input) throws IOException {
        input.mark(READ_LIMIT);
        try {
            final StringBuilder sb = new StringBuilder();
            final byte[] buffer = new byte[1024];
            int len;
            int bytesReceived = 0;

            while (bytesReceived < READ_LIMIT && (len = input.read(buffer)) != -1) {
                sb.append(new String(buffer, 0, len, StandardCharsets.UTF_8));
                bytesReceived += len;
                if (EPCIS_BODY_PATTERN.matcher(sb).find()) {
                    return true;
                }
            }
            return false;
        } finally {
            input.reset();
        }
    }

    /**
     * Detect if the provided input is XML or JSON/JSON-LD by reading initial bytes of the input stream.
     * Starts with '<' means xml and starts with '{' means JSON/JSON-LD
     */
    public static boolean isJson(final BufferedInputStream input) throws IOException {
        input.mark(FORMAT_SNIFF_LIMIT);
        try {
            for (int i = 0; i < FORMAT_SNIFF_LIMIT; i++) {
                final int b = input.read();
                if (b == -1) return false; // empty body cannot detect anything
                if (b == '{' || b == '[') return true; // JSON object or array of events
                if (b == '<') return false;  // XML declaration
            }
            return false; // FORMAT_SNIFF_LIMIT reached nothing was able to detect
        } finally {
            input.reset();
        }
    }

    /**
     * Detect if the document is a single XML event without the surrounding EPCISDocument.
     * EPCIS events are not in a namespace, only the document element is.
     */
    public static boolean isBareXmlEvent(final BufferedInputStream input) throws IOException {
        input.mark(ROOT_ELEMENT_LIMIT);
        try {
            final XMLStreamReader reader =
                    XML_INPUT_FACTORY.createXMLStreamReader(new ByteArrayInputStream(input.readNBytes(ROOT_ELEMENT_LIMIT)));
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    final String namespace = reader.getNamespaceURI();
                    return (namespace == null || namespace.isEmpty())
                            && EPCIS.EPCIS_EVENT_TYPES.contains(reader.getLocalName());
                }
            }
            return false;
        } catch (XMLStreamException e) {
            return false; // not XML
        } finally {
            input.reset();
        }
    }
}
