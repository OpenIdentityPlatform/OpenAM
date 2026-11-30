/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance with the
 * License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and include
 * the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
 * Header, with the fields enclosed by brackets [] replaced by your own identifying
 * information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2026 3A Systems, LLC.
 */
package org.openidentityplatform.openam.server;

import static org.testng.Assert.assertEquals;

import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.forgerock.openam.rest.LegacyRestletConfigurationListener;
import org.testng.annotations.Test;
import org.w3c.dom.NodeList;

public class LegacyRestletConfigurationRegistrationTest {

    @Test
    public void shouldRegisterLegacyRestletConfigurationListener() throws Exception {
        Path webXml = Path.of(System.getProperty("basedir", System.getProperty("user.dir")),
                "src/main/webapp/WEB-INF/web.xml");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList listeners = factory.newDocumentBuilder().parse(webXml.toFile())
                .getElementsByTagNameNS("*", "listener-class");
        String listenerClass = LegacyRestletConfigurationListener.class.getName();
        int registrations = 0;
        for (int i = 0; i < listeners.getLength(); i++) {
            if (listenerClass.equals(listeners.item(i).getTextContent().trim())) {
                registrations++;
            }
        }
        assertEquals(registrations, 1, "web.xml must register the legacy Restlet configuration listener once");
    }
}
