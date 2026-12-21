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
import static org.testng.Assert.expectThrows;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.forgerock.openam.saml2.UtilProxySAMLAuthenticator;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import com.sun.identity.liberty.ws.paos.PAOSRequest;
import com.sun.identity.saml2.common.SAML2Constants;
import com.sun.identity.saml2.common.SAML2Exception;
import com.sun.identity.saml2.common.SAML2Utils;
import com.sun.identity.saml2.jaxb.metadata.AssertionConsumerServiceElement;
import com.sun.identity.saml2.jaxb.metadata.IDPSSODescriptorElement;
import com.sun.identity.saml2.jaxb.metadata.SPSSODescriptorElement;
import com.sun.identity.saml2.meta.SAML2MetaManager;
import com.sun.identity.saml2.meta.SAML2MetaUtils;
import com.sun.identity.saml2.protocol.AuthnRequest;
import com.sun.identity.shared.encode.URLEncDec;
import com.sun.identity.shared.xml.XMLUtils;

public class SPSSOFederateTest {

    private static final String SP = "urn:example:sp";
    private static final String ACS = "https://sp.example.org/acs?realm=one%26two&lang=en";
    private static final String PLAIN_ACS = "https://sp.example.org/acs?realm=one&lang=en";
    private static final String UPPER_HOST_ACS = "https://SP.example.org/acs?realm=one&lang=en";
    private static final String LITERAL_ACS = "https://sp.example.org/acs?realm=one&amp;lang=en";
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

    @DataProvider
    public Object[][] requestBindings() {
        return new Object[][] {{SAML2Constants.HTTP_POST}, {SAML2Constants.HTTP_REDIRECT}};
    }

    @Test(dataProvider = "requestBindings")
    public void resolvesLiteralAmpersandEntityWithoutDecodingItAgain(String binding) throws Exception {
        AuthnRequest received = receive(createRequest(false, Map.of(), LITERAL_ACS), binding);

        assertThat(resolve(received, LITERAL_ACS)).isEqualTo(LITERAL_ACS);
        assertThat(received.getAssertionConsumerServiceURL()).isEqualTo(LITERAL_ACS);
    }

    @Test(dataProvider = "requestBindings")
    public void prefersDirectAcsMatchRegardlessOfMetadataOrder(String binding) throws Exception {
        for (String location : List.of(PLAIN_ACS, LITERAL_ACS)) {
            AuthnRequest received = receive(createRequest(false, Map.of(), location), binding);

            assertThat(resolve(received, PLAIN_ACS, LITERAL_ACS)).isEqualTo(location);
            assertThat(resolve(received, LITERAL_ACS, PLAIN_ACS)).isEqualTo(location);
        }
    }

    @Test(dataProvider = "requestBindings")
    public void resolvesDoubleEscapedAcsFromOlderOpenAmSp(String binding) throws Exception {
        AuthnRequest request = createRequest(false, Map.of());
        // Older SPs escaped the URL before passing it to the XML serializer.
        request.setAssertionConsumerServiceURL("https://sp.example.org/acs?realm=one%26two&amp;lang=en");
        AuthnRequest received = receive(request, binding);

        assertThat(resolve(received, ACS)).isEqualTo(ACS);
    }

    @Test(dataProvider = "requestBindings")
    public void resolvesLegacyAcsWhenOnlyHostCaseDiffers(String binding) throws Exception {
        AuthnRequest request = createRequest(false, Map.of(), PLAIN_ACS);
        request.setAssertionConsumerServiceURL(LITERAL_ACS);
        AuthnRequest received = receive(request, binding);

        assertThat(received.getAssertionConsumerServiceURL()).isEqualTo(LITERAL_ACS);
        assertThat(received.getProtocolBinding()).isEqualTo(SAML2Constants.HTTP_POST);
        assertThat(resolve(received, UPPER_HOST_ACS)).isEqualTo(UPPER_HOST_ACS);
    }

    @Test
    public void prefersExactLegacyAcsRegardlessOfMetadataOrder() throws Exception {
        AuthnRequest received = receive(createRequest(false, Map.of(), LITERAL_ACS), SAML2Constants.HTTP_POST);

        assertThat(resolve(received, UPPER_HOST_ACS, PLAIN_ACS)).isEqualTo(PLAIN_ACS);
        assertThat(resolve(received, PLAIN_ACS, UPPER_HOST_ACS)).isEqualTo(PLAIN_ACS);
    }

    @Test
    public void legacyMatchPreservesCaseOutsideTheHost() throws Exception {
        for (String url : List.of("HTTPS://sp.example.org/acs?realm=one&amp;lang=en",
                "https://sp.example.org/ACS?realm=one&amp;lang=en",
                "https://sp.example.org/acs?realm=one&amp;lang=EN",
                "https://sp.example.org/acs?realm=one&AMP;lang=en")) {
            AuthnRequest received = receive(createRequest(false, Map.of(), url), SAML2Constants.HTTP_POST);

            SAML2Exception error = expectThrows(SAML2Exception.class, () -> resolve(received, UPPER_HOST_ACS));
            assertThat(error.getErrorCode()).isEqualTo("invalidAssertionConsumerServiceURL");
        }
    }

    @Test
    public void usesRegisteredLocationAndBindingWhenProtocolBindingIsOmitted() throws Exception {
        AuthnRequest request = createRequest(false, Map.of(), LITERAL_ACS);
        request.setProtocolBinding(null);
        AuthnRequest received = receive(request, SAML2Constants.HTTP_POST);
        String otherCase = "https://SP.example.org/acs?realm=one&amp;lang=en";

        assertThat(resolve(received, postAndArtifact(PLAIN_ACS, otherCase), SAML2Constants.HTTP_ARTIFACT))
                .isEqualTo(otherCase);
        assertThat(resolve(received, postAndArtifact(otherCase, LITERAL_ACS), SAML2Constants.HTTP_ARTIFACT))
                .isEqualTo(LITERAL_ACS);
    }

    @Test
    public void rejectsUnregisteredAcsEvenWhenItContainsAnEntity() throws Exception {
        AuthnRequest received = receive(createRequest(false, Map.of(), LITERAL_ACS), SAML2Constants.HTTP_POST);

        SAML2Exception error = expectThrows(SAML2Exception.class, () -> resolve(received, ACS));
        assertThat(error.getErrorCode()).isEqualTo("invalidAssertionConsumerServiceURL");
    }

    private static AuthnRequest receive(AuthnRequest request, String binding) throws Exception {
        String xml = request.toXMLString(true, true);
        String parameter = SAML2Constants.HTTP_POST.equals(binding)
                ? SAML2Utils.encodeForPOST(xml) : URLEncDec.decode(SAML2Utils.encodeForRedirect(xml));
        HttpServletRequest http = mock(HttpServletRequest.class);
        when(http.getParameter(SAML2Constants.SAML_REQUEST)).thenReturn(parameter);
        Method reader = UtilProxySAMLAuthenticator.class.getDeclaredMethod("getAuthnRequest",
                HttpServletRequest.class, boolean.class, String.class);
        reader.setAccessible(true);
        return (AuthnRequest) reader.invoke(null, http, false, binding);
    }

    private static String resolve(AuthnRequest request, String... locations) throws Exception {
        return resolve(request, descriptor(SAML2Constants.HTTP_POST, locations), SAML2Constants.HTTP_POST);
    }

    private static String resolve(AuthnRequest request, SPSSODescriptorElement sp, String expectedBinding)
            throws Exception {
        SAML2MetaManager manager = mock(SAML2MetaManager.class);
        when(manager.getSPSSODescriptor("/", SP)).thenReturn(sp);
        SAML2MetaManager original = IDPSSOUtil.metaManager;
        try {
            IDPSSOUtil.metaManager = manager;
            StringBuffer binding = new StringBuffer();
            String url = IDPSSOUtil.getACSurl(SP, "/", request, null, binding);
            assertThat(binding.toString()).isEqualTo(expectedBinding);
            return url;
        } finally {
            IDPSSOUtil.metaManager = original;
        }
    }

    // Check the wire format independently of OpenAM's request parser.
    private static Element parse(String xml) throws Exception {
        InputSource source = new InputSource(new StringReader(xml));
        return XMLUtils.getSafeDocumentBuilder(false).parse(source).getDocumentElement();
    }

    private static SPSSODescriptorElement postAndArtifact(String post, String artifact) throws Exception {
        SPSSODescriptorElement sp = descriptor(SAML2Constants.HTTP_POST, post, artifact);
        AssertionConsumerServiceElement second = (AssertionConsumerServiceElement) sp.getAssertionConsumerService().get(1);
        second.setBinding(SAML2Constants.HTTP_ARTIFACT);
        return sp;
    }

    private static SPSSODescriptorElement descriptor(String binding, String... locations) throws Exception {
        StringBuilder endpoints = new StringBuilder();
        for (int i = 0; i < locations.length; i++) {
            endpoints.append("<AssertionConsumerService index='").append(7 + i)
                    .append("' isDefault='").append(i == 0).append("' Binding='").append(binding)
                    .append("' Location='").append(XMLUtils.escapeSpecialCharacters(locations[i])).append("'/>");
        }
        String metadata = "<EntityDescriptor xmlns='urn:oasis:names:tc:SAML:2.0:metadata' entityID='" + SP + "'>"
                + "<SPSSODescriptor protocolSupportEnumeration='urn:oasis:names:tc:SAML:2.0:protocol'>"
                + endpoints + "</SPSSODescriptor></EntityDescriptor>";
        return SAML2MetaUtils.getSPSSODescriptor(SAML2MetaUtils.getEntityDescriptorElement(metadata));
    }

    private static AuthnRequest createRequest(boolean ecp, Map<String, List<String>> params) throws Exception {
        return createRequest(ecp, params, ACS);
    }

    private static AuthnRequest createRequest(boolean ecp, Map<String, List<String>> params, String location)
            throws Exception {
        SPSSODescriptorElement sp = descriptor(ecp ? SAML2Constants.PAOS : SAML2Constants.HTTP_POST, location);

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
