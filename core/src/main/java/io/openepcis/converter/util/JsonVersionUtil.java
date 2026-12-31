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
import io.openepcis.model.epcis.SensorReport;
import io.openepcis.model.epcis.util.CbvTerms;
import org.apache.commons.lang3.Strings;

/**
 * Writes a JSON document or event the way an EPCIS 2.x version writes it. No content is left out. EPCIS 2.1 uses the
 * plain GS1 Web Vocabulary names for masterDataAvailableFor, in EPCIS 2.0 the name and everything inside it needs the
 * gs1: prefix.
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

  /** Write masterDataAvailableFor and the CBV words of an event as the version writes them. */
  public static void changeEvent(final ObjectNode event, final EPCISVersion toVersion) {
    changeCbvWords(event, toVersion);

    final boolean plainNames = toVersion.compareTo(EPCISVersion.VERSION_2_1_0) >= 0;
    if (plainNames) {
      changeSensorTypes(event);
    }
    final JsonNode masterData =
        event.remove(plainNames ? EPCIS.MASTER_DATA_AVAILABLE_FOR_WITH_PREFIX : EPCIS.MASTER_DATA_AVAILABLE_FOR);
    if (masterData != null) {
      event.set(plainNames ? EPCIS.MASTER_DATA_AVAILABLE_FOR : EPCIS.MASTER_DATA_AVAILABLE_FOR_WITH_PREFIX,
          changeMasterData(masterData, plainNames));
    }
  }

  private static void changeCbvWords(final ObjectNode event, final EPCISVersion toVersion) {
    changeCbvWord(event, EPCIS.BIZ_STEP, EPCIS.BIZ_STEP_WEBURI_CBV_PREFIX, toVersion);
    changeCbvWord(event, EPCIS.DISPOSITION, EPCIS.DISPOSITION_WEBURI_CBV_PREFIX, toVersion);
    changeCbvWord(event.path(EPCIS.ERROR_DECLARATION), EPCIS.REASON, EPCIS.ERR_REASON_WEBURI_CBV_PREFIX, toVersion);
    event.path(EPCIS.BIZ_TRANSACTION_LIST)
        .forEach(item -> changeCbvWord(item, EPCIS.TYPE, EPCIS.BIZ_TRANSACTION_WEBURI_CBV_PREFIX, toVersion));
    event.path(EPCIS.SOURCE_LIST)
        .forEach(item -> changeCbvWord(item, EPCIS.TYPE, EPCIS.SRC_DEST_WEBURI_CBV_PREFIX, toVersion));
    event.path(EPCIS.DESTINATION_LIST)
        .forEach(item -> changeCbvWord(item, EPCIS.TYPE, EPCIS.SRC_DEST_WEBURI_CBV_PREFIX, toVersion));

    // The set and unset lists
    event.path(EPCIS.PERSISTENT_DISPOSITION).forEach(list -> {
      if (list instanceof ArrayNode words) {
        for (int i = 0; i < words.size(); i++) {
          words.set(i, cbvWord(words.get(i), EPCIS.DISPOSITION_WEBURI_CBV_PREFIX, toVersion));
        }
      }
    });
  }

  /** From 2.1 on a measurement type is only the plain term, a GS1 Web Vocabulary link is not allowed. */
  private static void changeSensorTypes(final ObjectNode event) {
    event.path(EPCIS.SENSOR_ELEMENT_LIST).forEach(element -> element.path(EPCIS.SENSOR_REPORT).forEach(report -> {
      if (report instanceof ObjectNode object && object.path(EPCIS.TYPE).isTextual()) {
        object.put(EPCIS.TYPE, SensorReport.toJsonSensorType(object.path(EPCIS.TYPE).textValue()));
      }
    }));
  }

  private static void changeCbvWord(
      final JsonNode parent, final String field, final String webUriPrefix, final EPCISVersion toVersion) {
    if (parent instanceof ObjectNode object && object.has(field)) {
      object.set(field, cbvWord(object.get(field), webUriPrefix, toVersion));
    }
  }

  private static JsonNode cbvWord(final JsonNode word, final String webUriPrefix, final EPCISVersion toVersion) {
    return word.isTextual() ? TextNode.valueOf(CbvTerms.forJson(word.textValue(), webUriPrefix, toVersion)) : word;
  }

  /** Entries that are only a link stay a link in 2.1. In 2.0 a link would be read as text, so it becomes an id. */
  private static JsonNode changeMasterData(final JsonNode masterData, final boolean plainNames) {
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
