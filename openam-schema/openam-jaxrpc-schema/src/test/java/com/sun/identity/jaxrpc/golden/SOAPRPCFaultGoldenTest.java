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
package com.sun.identity.jaxrpc.golden;

import static org.assertj.core.api.Assertions.assertThat;

import com.iplanet.am.sdk.remote.AMRemoteException;
import com.iplanet.am.sdk.remote.DirectoryManagerIF;
import com.iplanet.sso.SSOException;
import com.sun.identity.entity.EntityException;
import com.sun.identity.entity.EntityObjectIF;
import com.sun.identity.federation.common.FSRemoteException;
import com.sun.identity.federation.services.FSAssertionManagerIF;
import com.sun.identity.idm.IdRepoDuplicateObjectException;
import com.sun.identity.idm.IdRepoException;
import com.sun.identity.liberty.ws.security.SecurityTokenException;
import com.sun.identity.liberty.ws.security.SecurityTokenManagerIF;
import com.sun.identity.saml.AssertionManagerIF;
import com.sun.identity.saml.common.SAMLException;
import com.sun.identity.shared.jaxrpc.SOAPRPCFaultWriter;
import com.sun.identity.shared.jaxrpc.SOAPRPCResponseWriter;
import com.sun.identity.shared.jaxrpc.golden.GoldenCase;
import com.sun.identity.shared.jaxrpc.golden.GoldenCases;
import com.sun.identity.sm.SMSException;
import com.sun.identity.sm.jaxrpc.SMSObjectIF;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class SOAPRPCFaultGoldenTest {
    private static final String CORE = "openam-core/src/test/resources";
    private static final String FEDERATION = "openam-federation/openam-federation-library/src/test/resources";

    private Locale savedLocale;

    @BeforeClass(alwaysRun = true)
    public void pinLocale() {
        savedLocale = Locale.getDefault();
        Locale.setDefault(Locale.US);
        ResourceBundle.clearCache();
    }

    @AfterClass(alwaysRun = true)
    public void restoreLocale() {
        Locale.setDefault(savedLocale);
        ResourceBundle.clearCache();
    }

    @DataProvider
    public Object[][] declaredFaults() {
        return new Object[][] {
            {CORE, SMSObjectIF.class, "create__faultSMSException", SMSException.class},
            {CORE, SMSObjectIF.class, "create__faultSMSExceptionNoArg", SMSException.class},
            {CORE, SMSObjectIF.class, "create__faultNullMessageArg", SMSException.class},
            {CORE, DirectoryManagerIF.class, "verifyAndGetOrgDN__faultSSOException", SSOException.class},
            {CORE, DirectoryManagerIF.class, "create_idrepo__throwsSubclass", IdRepoException.class},
            {CORE, DirectoryManagerIF.class, "getGroupFilterAndScope__faultAMRemoteExceptionNullArg",
                    AMRemoteException.class},
            {CORE, DirectoryManagerIF.class, "getGroupFilterAndScope__faultAMRemoteExceptionNoMessageArgs",
                    AMRemoteException.class},
            {CORE, EntityObjectIF.class, "createEntity__faultEntityException", EntityException.class},
            {FEDERATION, AssertionManagerIF.class, "getAssertion__faultSAMLException", SAMLException.class},
            {FEDERATION, FSAssertionManagerIF.class, "getAssertion__faultFSRemoteExceptionNoArg",
                    FSRemoteException.class},
            {FEDERATION, SecurityTokenManagerIF.class, "getSAMLAuthenticationToken__faultSecurityTokenExceptionNoArg",
                    SecurityTokenException.class}
        };
    }

    @Test
    public void securityTokenFaultDeclaresCollectionNamespaceOnEachMessageArg() throws Exception {
        List<String> list = new ArrayList<>(List.of("leaf"));
        Map<String, List<String>> map = new HashMap<>(Map.of("key", list));
        SAMLException fault = new SAMLException("amUtilMsgs", "userAlreadyExist", new Object[] {map, list});
        byte[] actual = SOAPRPCFaultWriter.declaredFault(SOAPRPCResponseWriter.envelopeFor(SecurityTokenManagerIF.class),
                SAMLException.class, fault);

        String declaration = " xmlns:ans2=\"http://java.sun.com/jax-rpc-ri/internal\"";
        String listAttributes = " xsi:type=\"ans2:arrayList\" enc:arrayType=\"xsd:anyType[1]\">";
        String leaf = "<item xsi:type=\"xsd:string\">leaf</item>";
        assertThat(new String(actual, StandardCharsets.UTF_8)).contains(
                "<item" + declaration + " xsi:type=\"ans2:hashMap\" enc:arrayType=\"ans2:mapEntry[1]\">"
                + "<item xsi:type=\"ans2:mapEntry\"><key xsi:type=\"xsd:string\">key</key>"
                + "<value" + listAttributes + leaf + "</value></item></item>"
                + "<item" + declaration + listAttributes + leaf + "</item>");
    }

    @Test(dataProvider = "declaredFaults")
    public void declaredFaultMatchesRiBytes(String resources, Class<?> endpoint, String id,
            Class<? extends Exception> declaredType) throws Exception {
        List<GoldenCase> cases = CORE.equals(resources)
                ? CoreGoldenCases.forInterface(endpoint) : GoldenCases.forInterface(endpoint);
        GoldenCase golden = cases.stream().filter(candidate -> candidate.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing golden case " + endpoint.getSimpleName() + "/" + id));
        Method operation = Arrays.stream(endpoint.getMethods())
                .filter(method -> method.getName().equals(golden.operation())).findFirst().orElseThrow();
        assertThat(operation.getExceptionTypes()).contains(declaredType);
        if ("create_idrepo__throwsSubclass".equals(id)) {
            assertThat(golden.thrown()).isExactlyInstanceOf(IdRepoDuplicateObjectException.class);
        }

        Path response = GoldenRecorderTest.repositoryRoot().resolve(resources).resolve(GoldenCases.RESOURCE_ROOT)
                .resolve(endpoint.getSimpleName()).resolve(id + ".response.xml");
        byte[] actual = SOAPRPCFaultWriter.declaredFault(
                SOAPRPCResponseWriter.envelopeFor(endpoint), declaredType, golden.thrown());

        assertThat(actual).as("%s/%s", endpoint.getSimpleName(), id).isEqualTo(Files.readAllBytes(response));
    }
}
