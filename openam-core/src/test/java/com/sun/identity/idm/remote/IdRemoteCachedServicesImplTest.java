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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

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
public class IdRemoteCachedServicesImplTest extends PowerMockTestCase {
    private static final String REALM = "dc=example,dc=org";

    private IdRemoteCachedServicesImpl services;
    private SOAPClient client;
    private AMIdentity alice;
    private AMIdentity bob;

    @BeforeMethod
    public void setUp() throws Exception {
        mockStatic(IdServicesFactory.class, IdUtils.class, DNMapper.class, InjectorHolder.class);
        when(DNMapper.orgNameToDN(REALM)).thenReturn(REALM);
        SSOToken token = mock(SSOToken.class);
        when(token.getTokenID()).thenReturn(mock(SSOTokenID.class));
        alice = new AMIdentity(token, "alice", IdType.USER, REALM, null);
        bob = new AMIdentity(token, "bob", IdType.USER, REALM, null);
        when(IdUtils.getIdentity(token)).thenReturn(alice);

        // Exercise the SDK cache without registering a notification URL or starting a polling thread.
        client = mock(SOAPClient.class);
        services = Whitebox.newInstance(IdRemoteCachedServicesImpl.class);
        Whitebox.setInternalState(IdRemoteCachedServicesImpl.class, "maxSize", 10);
        Whitebox.setInternalState(services, "idRepoCache", new Cache(10));
        Whitebox.setInternalState(services, "cacheStats", mock(IdCacheStats.class));
        Whitebox.setInternalState(services, "client", client);
        Whitebox.setInternalState(services, "sessionCookies", mock(SessionCookies.class));
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
    }

    @DataProvider
    public Object[][] readsAndInvalidations() {
        return new Object[][] {
                {null, false}, {null, true},
                {Set.of("cn"), false}, {Set.of("cn"), true}
        };
    }

    @Test(dataProvider = "readsAndInvalidations")
    public void shouldDiscardLateResponseOnCacheMiss(Set<String> attributes, boolean global) throws Exception {
        when(client.send(any(), any(), any())).thenReturn(Map.of("cn", Set.of("bob")));
        assertEquals(bob.getAttributes().get("cn"), Set.of("bob"));

        delayReadAcrossInvalidation(attributes, global, false);

        assertEquals(readName(attributes), Set.of("new"), "The first read after invalidation should fetch fresh data");
        assertEquals(readName(attributes), Set.of("new"), "The fresh response should be cached");
        if (!global) {
            assertEquals(bob.getAttributes().get("cn"), Set.of("bob"));
        }
    }

    @Test(dataProvider = "readsAndInvalidations")
    public void shouldKeepNewerCacheEntry(Set<String> attributes, boolean global) throws Exception {
        delayReadAcrossInvalidation(attributes, global, true);

        assertEquals(readName(attributes), Set.of("new"));
    }

    @Test(dataProvider = "readsAndInvalidations")
    public void shouldKeepReloadedAttributesInPartialEntry(Set<String> attributes, boolean global) throws Exception {
        // Force a load into an existing block with only a subset of Alice's attributes.
        when(client.send(any(), any(), any())).thenReturn(Map.of("sn", Set.of("smith")));
        assertEquals(alice.getAttributes(Set.of("sn")).get("sn"), Set.of("smith"));

        delayReadAcrossInvalidation(attributes, global, true);

        assertEquals(readName(attributes), Set.of("new"));
    }

    private void delayReadAcrossInvalidation(Set<String> attributes, boolean global, boolean refresh)
            throws Exception {
        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(client.send(any(), any(), any())).thenAnswer(call -> {
            Map<String, Set<String>> response = Map.of("cn", Set.of("old"));
            captured.countDown();
            assertTrue(release.await(10, SECONDS), "Invalidation did not finish while SOAP was pending");
            return response;
        }).thenReturn(Map.of("cn", Set.of("new"))).thenThrow(new AssertionError("Expected a cache hit"));

        FutureTask<Object> first = new FutureTask<>(() -> readName(attributes));
        new Thread(first, "remote-idrepo-reader").start();
        try {
            assertTrue(captured.await(10, SECONDS), "The first read did not reach SOAP");
            if (global) {
                services.clearCache();
            } else {
                services.dirtyCache(alice.getUniversalId(), IdRepoListener.OBJECT_CHANGED, false, false, Set.of());
            }
            if (refresh) {
                assertEquals(readName(attributes), Set.of("new"));
            }
        } finally {
            release.countDown();
        }
        assertEquals(first.get(10, SECONDS), Set.of("old"));
    }

    private Object readName(Set<String> attributes) throws Exception {
        return (attributes == null ? alice.getAttributes() : alice.getAttributes(attributes)).get("cn");
    }
}
