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

package com.sun.identity.saml2.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import com.sun.identity.liberty.ws.paos.PAOSRequest;
import com.sun.identity.saml2.common.SAML2Constants;
import com.sun.identity.saml2.common.SAML2Utils;
import com.sun.identity.saml2.jaxb.metadata.IDPSSODescriptorElement;
import com.sun.identity.saml2.jaxb.metadata.SPSSODescriptorElement;
import com.sun.identity.saml2.meta.SAML2MetaManager;
import com.sun.identity.saml2.meta.SAML2MetaUtils;
import com.sun.identity.saml2.protocol.AuthnRequest;
import com.sun.identity.shared.xml.XMLUtils;

public class SPSSOFederateTest {

    private static final String SP = "urn:example:sp";
    private static final String ACS = "https://sp.example.org/acs?realm=one%26two&lang=en";
    private static final String DESTINATION = "https://idp.example.org/sso?realm=one&lang=en";

    @Test
    public void preservesQueryParametersInAcsAndDestination() throws Exception {
        AuthnRequest request = createRequest(false, Map.of());
        Element xml = parse(request.toXMLString(true, true));

        assertThat(xml.getAttribute("AssertionConsumerServiceURL")).isEqualTo(ACS);
        assertThat(xml.getAttribute("Destination")).isEqualTo(DESTINATION);
        assertThat(xml.getAttribute("ProtocolBinding")).isEqualTo(SAML2Constants.HTTP_POST);
    }

    @Test
    public void explicitAcsIndexOmitsUrlAndBinding() throws Exception {
        AuthnRequest request = createRequest(false, Map.of(SAML2Constants.ACS_URL_INDEX, List.of("7")));
        Element xml = parse(request.toXMLString(true, true));

        assertThat(xml.getAttribute("AssertionConsumerServiceIndex")).isEqualTo("7");
        assertThat(xml.hasAttribute("AssertionConsumerServiceURL")).isFalse();
        assertThat(xml.hasAttribute("ProtocolBinding")).isFalse();
    }

    @Test
    public void ecpHeaderAndBodyPreserveTheSameAcsUrl() throws Exception {
        AuthnRequest request = createRequest(true, Map.of());
        PAOSRequest header = new PAOSRequest(request.getAssertionConsumerServiceURL(),
                SAML2Constants.PAOS_ECP_SERVICE, null, true, SAML2Constants.SOAP_ACTOR_NEXT);

        assertThat(parse(request.toXMLString(true, true)).getAttribute("AssertionConsumerServiceURL")).isEqualTo(ACS);
        assertThat(parse(header.toXMLString(true, true)).getAttribute("responseConsumerURL")).isEqualTo(ACS);
    }

    // AuthnRequestImpl unescapes the DOM attribute again, which would hide double escaping.
    private static Element parse(String xml) throws Exception {
        InputSource source = new InputSource(new StringReader(xml));
        return XMLUtils.getSafeDocumentBuilder(false).parse(source).getDocumentElement();
    }

    private static AuthnRequest createRequest(boolean ecp, Map<String, List<String>> params) throws Exception {
        String binding = ecp ? SAML2Constants.PAOS : SAML2Constants.HTTP_POST;
        String metadata = "<EntityDescriptor xmlns='urn:oasis:names:tc:SAML:2.0:metadata' entityID='" + SP + "'>"
                + "<SPSSODescriptor protocolSupportEnumeration='urn:oasis:names:tc:SAML:2.0:protocol'>"
                + "<AssertionConsumerService index='7' isDefault='true' Binding='" + binding
                + "' Location='https://sp.example.org/acs?realm=one%26two&amp;lang=en'/>"
                + "</SPSSODescriptor></EntityDescriptor>";
        SPSSODescriptorElement sp = SAML2MetaUtils.getSPSSODescriptor(
                SAML2MetaUtils.getEntityDescriptorElement(metadata));

        // The binding check looks up the hosted SP independently of the descriptor passed to the builder.
        SAML2MetaManager manager = mock(SAML2MetaManager.class);
        when(manager.getSPSSODescriptor("/", SP)).thenReturn(sp);
        Field field = SAML2Utils.class.getDeclaredField("saml2MetaManager");
        field.setAccessible(true);
        Object original = field.get(null);
        try {
            field.set(null, manager);
            return SPSSOFederate.createAuthnRequest(null, null, "/", SP, ecp ? null : "urn:example:idp",
                    params, Map.of(SAML2Constants.INCLUDE_REQUESTED_AUTHN_CONTEXT, List.of("false")), List.of(),
                    sp, ecp ? null : mock(IDPSSODescriptorElement.class), ecp ? null : DESTINATION, ecp);
        } finally {
            field.set(null, original);
        }
    }
}
