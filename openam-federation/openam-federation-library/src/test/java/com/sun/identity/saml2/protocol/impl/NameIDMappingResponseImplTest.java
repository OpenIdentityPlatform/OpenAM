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
package com.sun.identity.saml2.protocol.impl;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import javax.xml.namespace.QName;

import com.sun.identity.saml2.assertion.AssertionFactory;
import com.sun.identity.saml2.assertion.NameID;
import com.sun.identity.saml2.common.SAML2Constants;
import com.sun.identity.saml2.protocol.Extensions;
import com.sun.identity.saml2.protocol.NameIDMappingResponse;
import com.sun.identity.saml2.protocol.ProtocolFactory;
import com.sun.identity.saml2.protocol.Status;
import com.sun.identity.saml2.protocol.StatusCode;
import com.sun.identity.shared.xml.XMLUtils;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

import static com.sun.identity.saml2.common.SAML2Constants.ASSERTION_NAMESPACE_URI;
import static com.sun.identity.saml2.common.SAML2Constants.PROTOCOL_NAMESPACE;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;

public class NameIDMappingResponseImplTest {

    @DataProvider
    public Object[][] identifiers() {
        QName extensions = new QName(PROTOCOL_NAMESPACE, "Extensions");
        QName status = new QName(PROTOCOL_NAMESPACE, "Status");
        QName nameID = new QName(ASSERTION_NAMESPACE_URI, "NameID");
        QName encryptedID = new QName(ASSERTION_NAMESPACE_URI, "EncryptedID");
        return new Object[][]{
                {false, true, List.of(extensions, status, nameID)},
                {true, true, List.of(extensions, status, encryptedID)},
                {true, false, List.of(status, encryptedID)}
        };
    }

    @Test(dataProvider = "identifiers")
    public void writesStatusBeforeMappedIdentifier(boolean encrypted, boolean withExtensions,
            List<QName> expectedChildren) throws Exception {
        ProtocolFactory protocol = ProtocolFactory.getInstance();
        AssertionFactory assertions = AssertionFactory.getInstance();
        NameIDMappingResponse response = protocol.createNameIDMappingResponse();
        response.setID("_response");
        response.setVersion(SAML2Constants.VERSION_2_0);
        response.setIssueInstant(new Date());
        if (withExtensions) {
            Extensions extensions = protocol.createExtensions();
            extensions.setAny(List.of("<example:Value xmlns:example='urn:example'/>"));
            response.setExtensions(extensions);
        }
        StatusCode code = protocol.createStatusCode();
        code.setValue(SAML2Constants.SUCCESS);
        Status status = protocol.createStatus();
        status.setStatusCode(code);
        response.setStatus(status);

        if (encrypted) {
            response.setEncryptedID(assertions.createEncryptedID(
                    "<saml:EncryptedID xmlns:saml='" + ASSERTION_NAMESPACE_URI + "'>"
                    + "<xenc:EncryptedData xmlns:xenc='http://www.w3.org/2001/04/xmlenc#'>"
                    + "<xenc:CipherData><xenc:CipherValue>QUJDRA==</xenc:CipherValue></xenc:CipherData>"
                    + "</xenc:EncryptedData></saml:EncryptedID>"));
        } else {
            NameID nameID = assertions.createNameID();
            nameID.setValue("mapped");
            response.setNameID(nameID);
        }

        Document document = XMLUtils.toDOMDocument(response.toXMLString(true, true), null);
        assertNotNull(document);
        List<QName> children = new ArrayList<>();
        for (Node child = document.getDocumentElement().getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                children.add(new QName(child.getNamespaceURI(), child.getLocalName()));
            }
        }
        assertEquals(children, expectedChildren);
    }
}
