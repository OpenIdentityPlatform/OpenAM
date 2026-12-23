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
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.forgerock.openam.saml2.UtilProxySAMLAuthenticator;
import org.forgerock.openam.utils.AMKeyProvider;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import com.sun.identity.liberty.ws.paos.PAOSRequest;
import com.sun.identity.saml2.assertion.Assertion;
import com.sun.identity.saml2.assertion.AssertionFactory;
import com.sun.identity.saml2.assertion.Subject;
import com.sun.identity.saml2.assertion.SubjectConfirmation;
import com.sun.identity.saml2.assertion.SubjectConfirmationData;
import com.sun.identity.saml2.common.SAML2Constants;
import com.sun.identity.saml2.common.SAML2Exception;
import com.sun.identity.saml2.common.SAML2Utils;
import com.sun.identity.saml2.jaxb.metadata.AssertionConsumerServiceElement;
import com.sun.identity.saml2.jaxb.metadata.IDPSSODescriptorElement;
import com.sun.identity.saml2.jaxb.metadata.SPSSODescriptorElement;
import com.sun.identity.saml2.meta.SAML2MetaManager;
import com.sun.identity.saml2.meta.SAML2MetaUtils;
import com.sun.identity.saml2.protocol.AuthnRequest;
import com.sun.identity.saml2.protocol.ProtocolFactory;
import com.sun.identity.saml2.protocol.Response;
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

    @DataProvider
    public Object[][] recipientRequests() {
        return new Object[][] {
                {SAML2Constants.HTTP_POST, false},
                {SAML2Constants.HTTP_REDIRECT, false},
                {SAML2Constants.HTTP_POST, true},
                {SAML2Constants.HTTP_REDIRECT, true}
        };
    }

    @Test(dataProvider = "recipientRequests")
    public void hostedSpAcceptsSignedRecipientWhenOnlyHostCaseDiffers(String binding, boolean legacy) throws Exception {
        AuthnRequest request = createRequest(false, Map.of(), PLAIN_ACS);
        if (legacy) {
            request.setAssertionConsumerServiceURL(LITERAL_ACS);
        }
        AuthnRequest received = receive(request, binding);
        SPSSODescriptorElement registered = descriptor(SAML2Constants.HTTP_POST, UPPER_HOST_ACS);
        SPSSODescriptorElement hosted = descriptor(SAML2Constants.HTTP_POST, PLAIN_ACS);
        assertSignedPostResponse(received, registered, UPPER_HOST_ACS, hosted, PLAIN_ACS);
    }

    @DataProvider
    public Object[][] competingAcsRequests() {
        return new Object[][] {
                {SAML2Constants.HTTP_POST, "?lang=", false},
                {SAML2Constants.HTTP_REDIRECT, "?lang=", false},
                {SAML2Constants.HTTP_POST, "?realm=one&lang=", false},
                {SAML2Constants.HTTP_REDIRECT, "?realm=one&lang=", false},
                {SAML2Constants.HTTP_POST, "?realm=one&lang=", true},
                {SAML2Constants.HTTP_REDIRECT, "?realm=one&lang=", true}
        };
    }

    @Test(dataProvider = "competingAcsRequests")
    public void prefersHostCaseDifferenceOverQueryCaseDifference(String binding, String query, boolean legacy)
            throws Exception {
        String hostedPrefix = "https://sp.example.org/acs" + query;
        String registeredPrefix = "https://SP.example.org/acs" + query;
        SPSSODescriptorElement hosted = artifactAndDefaultPost(hostedPrefix);
        SPSSODescriptorElement registered = artifactAndDefaultPost(registeredPrefix);
        AuthnRequest request = createRequest(false, Map.of(), hosted);
        if (legacy) {
            request.setAssertionConsumerServiceURL(
                    XMLUtils.escapeSpecialCharacters(request.getAssertionConsumerServiceURL()));
        }
        AuthnRequest received = receive(request, binding);
        assertThat(received.getProtocolBinding()).isEqualTo(SAML2Constants.HTTP_POST);

        assertSignedPostResponse(received, registered, registeredPrefix + "en", hosted, hostedPrefix + "en");
        Collections.reverse(registered.getAssertionConsumerService());
        assertSignedPostResponse(received, registered, registeredPrefix + "en", hosted, hostedPrefix + "en");
    }

    private static void assertSignedPostResponse(AuthnRequest request, SPSSODescriptorElement registered,
            String expectedDestination, SPSSODescriptorElement hosted, String expectedRecipient) throws Exception {
        String destination = resolve(request, registered, SAML2Constants.HTTP_POST);
        assertThat(destination).isEqualTo(expectedDestination);
        AMKeyProvider keys = new AMKeyProvider();
        X509Certificate certificate = keys.getX509Certificate("defaultkey");
        Response response = readSignedPostResponse(request, destination, keys, certificate, hosted);
        assertThat(response.getDestination()).isEqualTo(expectedDestination);
        Assertion assertion = (Assertion) response.getAssertion().get(0);
        assertThat(assertion.isSignatureValid(Set.of(certificate))).isTrue();
        SubjectConfirmation confirmation = (SubjectConfirmation) assertion.getSubject().getSubjectConfirmation().get(0);
        SubjectConfirmationData data = confirmation.getSubjectConfirmationData();
        assertThat(data.getInResponseTo()).isEqualTo(request.getID());
        SAML2Utils.validateRecipient(hosted, assertion.getID(), data);
        assertThat(data.getRecipient()).isEqualTo(expectedRecipient);
    }

    @DataProvider
    public Object[][] recipientLocations() {
        return new Object[][] {
                {"https://sp.example.org/acs", "https://SP.example.org/acs", "https://sp.example.org/acs"},
                {LITERAL_ACS, "https://SP.example.org/acs?realm=one&amp;lang=en", LITERAL_ACS},
                {"https://sp.example.org/ACS?realm=one&lang=en", UPPER_HOST_ACS, UPPER_HOST_ACS},
                {"https://sp.example.org/acs?realm=one&lang=EN", UPPER_HOST_ACS, UPPER_HOST_ACS}
        };
    }

    @Test(dataProvider = "recipientLocations")
    public void recipientPreservesOnlyHostnameCaseDifferences(String requested, String registered, String expected)
            throws Exception {
        AuthnRequest received = receive(createRequest(false, Map.of(), requested), SAML2Constants.HTTP_POST);
        SubjectConfirmation sc = IDPSSOUtil.getSubjectConfirmation(received, resolve(received, registered), 300);
        Element data = parse(sc.getSubjectConfirmationData().toXMLString(true, true));
        assertThat(data.getAttribute("Recipient")).isEqualTo(expected);
    }

    @Test
    public void unsolicitedConfirmationUsesRegisteredAcsWithoutRequestId() throws Exception {
        SubjectConfirmation sc = IDPSSOUtil.getSubjectConfirmation(null, UPPER_HOST_ACS, 300);
        Element data = parse(sc.getSubjectConfirmationData().toXMLString(true, true));
        assertThat(data.getAttribute("Recipient")).isEqualTo(UPPER_HOST_ACS);
        assertThat(data.hasAttribute("InResponseTo")).isFalse();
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

    private static Response readSignedPostResponse(AuthnRequest request, String destination, AMKeyProvider keys,
            X509Certificate certificate, SPSSODescriptorElement hosted) throws Exception {
        AssertionFactory factory = AssertionFactory.getInstance();
        Subject subject = factory.createSubject();
        subject.setSubjectConfirmation(List.of(IDPSSOUtil.getSubjectConfirmation(request, destination, 300)));
        Assertion assertion = factory.createAssertion();
        assertion.setID(SAML2Utils.generateID());
        assertion.setVersion(SAML2Constants.VERSION_2_0);
        assertion.setIssueInstant(new Date());
        assertion.setIssuer(SAML2Utils.createIssuer("urn:example:idp"));
        assertion.setSubject(subject);
        assertion.sign(keys.getPrivateKey("defaultkey"), certificate);

        Response response = ProtocolFactory.getInstance().createResponse();
        response.setID(SAML2Utils.generateID());
        response.setVersion(SAML2Constants.VERSION_2_0);
        response.setIssueInstant(new Date());
        response.setIssuer(assertion.getIssuer());
        response.setInResponseTo(request.getID());
        response.setDestination(XMLUtils.escapeSpecialCharacters(destination));
        response.setStatus(SAML2Utils.generateStatus(SAML2Constants.SUCCESS, null));
        response.setAssertion(List.of(assertion));

        HttpServletRequest post = mock(HttpServletRequest.class);
        when(post.getMethod()).thenReturn("POST");
        when(post.getParameter(SAML2Constants.SAML_RESPONSE))
                .thenReturn(SAML2Utils.encodeForPOST(response.toXMLString(true, true)));
        return withHostedSp(hosted, () -> SPACSUtils.getResponse(post, mock(HttpServletResponse.class), "/", SP,
                SAML2Utils.getSAML2MetaManager()).getResponse());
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

    private static SPSSODescriptorElement artifactAndDefaultPost(String prefix) throws Exception {
        SPSSODescriptorElement sp = descriptor(SAML2Constants.HTTP_POST, prefix + "EN", prefix + "en");
        AssertionConsumerServiceElement first = (AssertionConsumerServiceElement) sp.getAssertionConsumerService().get(0);
        first.setBinding(SAML2Constants.HTTP_ARTIFACT);
        first.setIsDefault(false);
        ((AssertionConsumerServiceElement) sp.getAssertionConsumerService().get(1)).setIsDefault(true);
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
        return createRequest(ecp, params, descriptor(ecp ? SAML2Constants.PAOS : SAML2Constants.HTTP_POST, location));
    }

    private static AuthnRequest createRequest(boolean ecp, Map<String, List<String>> params, SPSSODescriptorElement sp)
            throws Exception {
        return withHostedSp(sp, () -> SPSSOFederate.createAuthnRequest(null, null, "/", SP,
                ecp ? null : "urn:example:idp", params,
                Map.of(SAML2Constants.INCLUDE_REQUESTED_AUTHN_CONTEXT, List.of("false")), List.of(),
                sp, ecp ? null : mock(IDPSSODescriptorElement.class), ecp ? null : DESTINATION, ecp));
    }

    // Both the request builder and the POST reader check bindings in the hosted SP's metadata.
    private static <T> T withHostedSp(SPSSODescriptorElement sp, Callable<T> action) throws Exception {
        SAML2MetaManager manager = mock(SAML2MetaManager.class);
        when(manager.getSPSSODescriptor("/", SP)).thenReturn(sp);
        Field field = SAML2Utils.class.getDeclaredField("saml2MetaManager");
        field.setAccessible(true);
        Object original = field.get(null);
        try {
            field.set(null, manager);
            return action.call();
        } finally {
            field.set(null, original);
        }
    }
}
