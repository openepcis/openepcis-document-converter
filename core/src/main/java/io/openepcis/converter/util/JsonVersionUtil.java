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
package io.openepcis.converter.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.openepcis.constants.EPCIS;
import io.openepcis.constants.EPCISVersion;
import org.apache.commons.lang3.Strings;

/**
 * Changes a JSON document or event to another EPCIS 2.x version. EPCIS 2.1 uses the plain GS1 Web Vocabulary names for
 * masterDataAvailableFor, in EPCIS 2.0 the name and everything inside it needs the gs1: prefix.
 */
public final class JsonVersionUtil {

  // Start of every EPCIS context link, with or without a version
  private static final String EPCIS_CONTEXT_START = "https://ref.gs1.org/standards/epcis/";

  private JsonVersionUtil() {}

  /** Set the schemaVersion and the EPCIS context link of the version. */
  public static void changeHeader(final ObjectNode header, final EPCISVersion toVersion) {
    header.put(EPCIS.SCHEMA_VERSION, toVersion.getDocumentVersion());
    final JsonNode context = header.get(EPCIS.CONTEXT);
    final TextNode link = TextNode.valueOf(toVersion.getJSONContext());
    if (isEpcisContext(context)) {
      header.set(EPCIS.CONTEXT, link);
    } else if (context instanceof ArrayNode links) {
      for (int i = 0; i < links.size(); i++) {
        if (isEpcisContext(links.get(i))) {
          links.set(i, link);
        }
      }
    }
  }

  /** Write masterDataAvailableFor of an event with the names of the version. */
  public static void changeEvent(final ObjectNode event, final EPCISVersion toVersion) {
    final boolean plainNames = usesPlainNames(toVersion);
    final JsonNode masterData =
        event.remove(plainNames ? EPCIS.MASTER_DATA_AVAILABLE_FOR_WITH_PREFIX : EPCIS.MASTER_DATA_AVAILABLE_FOR);
    if (masterData != null) {
      event.set(plainNames ? EPCIS.MASTER_DATA_AVAILABLE_FOR : EPCIS.MASTER_DATA_AVAILABLE_FOR_WITH_PREFIX,
          changeMasterData(masterData, plainNames));
    }
  }

  public static boolean usesPlainNames(final EPCISVersion version) {
    return version.compareTo(EPCISVersion.VERSION_2_1_0) >= 0;
  }

  /** Entries that are only a link stay a link in 2.1. In 2.0 a link would be read as text, so it becomes an id. */
  public static JsonNode changeMasterData(final JsonNode masterData, final boolean plainNames) {
    if (masterData instanceof ArrayNode entries) {
      for (int i = 0; i < entries.size(); i++) {
        entries.set(i, changeMasterData(entries.get(i), plainNames));
      }
      return entries;
    }
    if (masterData.isTextual() && !plainNames) {
      return JsonNodeFactory.instance.objectNode().set(EPCIS.ID, masterData);
    }
    return changeNames(masterData, plainNames, false);
  }

  private static JsonNode changeNames(final JsonNode value, final boolean plainNames, final boolean isType) {
    if (value instanceof ArrayNode values) {
      for (int i = 0; i < values.size(); i++) {
        values.set(i, changeNames(values.get(i), plainNames, isType));
      }
      return values;
    }
    if (value instanceof ObjectNode object) {
      final ObjectNode result = JsonNodeFactory.instance.objectNode();
      object.properties().forEach(field -> result.set(changeName(field.getKey(), plainNames),
          changeNames(field.getValue(), plainNames,
              EPCIS.TYPE.equals(field.getKey()) || EPCIS.AT_TYPE.equals(field.getKey()))));
      return result;
    }
    // A type with gs1: is valid in both versions, a plain type only in 2.1
    return isType && !plainNames && value.isTextual() ? TextNode.valueOf(changeName(value.textValue(), false)) : value;
  }

  private static String changeName(final String name, final boolean plainNames) {
    if (plainNames) {
      return Strings.CS.removeStart(name, EPCIS.GS1_PREFIX);
    }
    // id, type and JSON-LD keywords are the same in both versions, a name with a colon has its own prefix or is a URI
    return EPCIS.ID.equals(name) || EPCIS.TYPE.equals(name) || name.startsWith("@") || name.contains(":")
        ? name : EPCIS.GS1_PREFIX + name;
  }

  private static boolean isEpcisContext(final JsonNode link) {
    return link != null && link.isTextual() && link.textValue().startsWith(EPCIS_CONTEXT_START);
  }
}
