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

import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.Source;
import javax.xml.transform.sax.SAXSource;
import java.io.InputStream;

/**
 * Wraps an XML document from a user for XSLT, so that it cannot open files in server or call addresses.
 */
public class SecureXmlSource {

    private static final String LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd";

    private SecureXmlSource() {
    }

    public static Source of(final InputStream document) throws ParserConfigurationException, SAXException {
        final XMLReader reader = SAXParserFactory.newDefaultNSInstance().newSAXParser().getXMLReader();
        // An external DTD is skipped, an external entity is refused with an error
        reader.setFeature(LOAD_EXTERNAL_DTD, false);
        reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        return new SAXSource(reader, new InputSource(document));
    }
}
