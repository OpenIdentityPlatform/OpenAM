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

package com.sun.identity.idm.remote;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;

import java.util.Map;
import java.util.Set;

import com.iplanet.am.util.Cache;
import com.iplanet.sso.SSOToken;
import com.iplanet.sso.SSOTokenID;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdServicesFactory;
import com.sun.identity.idm.IdType;
import com.sun.identity.idm.IdUtils;
import com.sun.identity.idm.common.IdCacheStats;
import com.sun.identity.shared.jaxrpc.SOAPClient;
import com.sun.identity.sm.DNMapper;
import org.forgerock.guice.core.InjectorHolder;
import org.forgerock.openam.session.SessionCookies;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, IdUtils.class, DNMapper.class, InjectorHolder.class})
@SuppressStaticInitializationFor({"com.sun.identity.idm.IdUtils", "com.sun.identity.sm.DNMapper"})
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*", "javax.xml.*", "org.w3c.*", "org.xml.*"})
public class IdRemoteEventListenerTest extends PowerMockTestCase {
    private static final String REALM = "dc=example,dc=org";

    private IdRemoteCachedServicesImpl services;
    private SSOToken token;
    private String remoteValue;

    @BeforeMethod
    public void setUp() throws Exception {
        mockStatic(IdServicesFactory.class, IdUtils.class, DNMapper.class, InjectorHolder.class);
        when(DNMapper.orgNameToDN(REALM)).thenReturn(REALM);
        IdUtils.supportedTypes = Set.of(IdType.USER);
        token = mock(SSOToken.class);
        when(token.getTokenID()).thenReturn(mock(SSOTokenID.class));
        AMIdentity reader = new AMIdentity(token, "reader", IdType.USER, REALM, null);
        when(IdUtils.getIdentity(token)).thenReturn(reader);

        // Use the SDK cache without registering a notification URL or starting a polling thread.
        SOAPClient client = mock(SOAPClient.class);
        when(client.send(any(), any(), any())).thenAnswer(call -> Map.of("cn", Set.of(remoteValue)));
        services = Whitebox.newInstance(IdRemoteCachedServicesImpl.class);
        Whitebox.setInternalState(IdRemoteCachedServicesImpl.class, "maxSize", 10);
        Whitebox.setInternalState(services, "idRepoCache", new Cache(10));
        Whitebox.setInternalState(services, "cacheStats", mock(IdCacheStats.class));
        Whitebox.setInternalState(services, "client", client);
        Whitebox.setInternalState(services, "sessionCookies", mock(SessionCookies.class));
        Whitebox.setInternalState(IdRepoListener.class, "cacheChecked", false);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);

        remoteValue = "old";
        assertEquals(readName("alice"), Set.of("old"));
        assertEquals(readName("bob"), Set.of("old"));
        remoteValue = "new";
        assertEquals(readName("alice"), Set.of("old"));
        assertEquals(readName("bob"), Set.of("old"));
    }

    @DataProvider
    public Object[][] globalEntityNames() {
        return new Object[][] {{attribute("entityName", "")}, {""}, {attribute("entityName", "not a DN")}};
    }

    @Test(dataProvider = "globalEntityNames")
    public void globalChangeShouldRefreshBothEntriesWithoutParsingAnIdentity(String entity) throws Exception {
        IdRemoteEventListener.sendIdRepoNotification("<EventNotification>"
                + attribute("method", "allObjectsChanged") + entity + "</EventNotification>");

        assertEquals(readName("alice"), Set.of("new"));
        assertEquals(readName("bob"), Set.of("new"));
    }

    @Test
    public void namedChangeShouldRefreshOnlyTheAffectedIdentity() throws Exception {
        IdRemoteEventListener.sendIdRepoNotification(objectChanged("id=alice,ou=user," + REALM));

        assertEquals(readName("alice"), Set.of("new"));
        assertEquals(readName("bob"), Set.of("old"));
    }

    @Test
    public void objectChangeWithoutAnIdentityShouldBeIgnored() throws Exception {
        IdRemoteEventListener.sendIdRepoNotification(objectChanged(""));

        assertEquals(readName("alice"), Set.of("old"));
        assertEquals(readName("bob"), Set.of("old"));
    }

    private Object readName(String name) throws Exception {
        return services.getAttributes(token, IdType.USER, name, REALM, null).get("cn");
    }

    private static String objectChanged(String name) {
        return "<EventNotification>" + attribute("method", "objectChanged") + attribute("entityName", name)
                + attribute("eventType", Integer.toString(IdRepoListener.OBJECT_CHANGED)) + "</EventNotification>";
    }

    private static String attribute(String name, String value) {
        return "<AttributeValuePair><Attribute name=\"" + name + "\"/><Value>"
                + value + "</Value></AttributeValuePair>";
    }
}
