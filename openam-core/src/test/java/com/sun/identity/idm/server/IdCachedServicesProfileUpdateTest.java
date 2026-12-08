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
 * Copyright 2026 3A Systems LLC.
 */

package com.sun.identity.idm.server;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.iplanet.sso.SSOToken;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.IdOperation;
import com.sun.identity.idm.IdRepo;
import com.sun.identity.idm.IdRepoException;
import com.sun.identity.idm.IdServicesFactory;
import com.sun.identity.idm.IdType;
import com.sun.identity.setup.AMSetupServlet;
import com.sun.identity.sm.DNMapper;
import com.sun.identity.sm.ServiceManager;
import org.forgerock.guice.core.InjectorHolder;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, ServiceManager.class, DNMapper.class,
        IdRepoAttributeValidatorManager.class, InjectorHolder.class, AMSetupServlet.class})
@SuppressStaticInitializationFor({"com.sun.identity.sm.ServiceManager", "com.sun.identity.sm.DNMapper"})
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*"})
public class IdCachedServicesProfileUpdateTest extends PowerMockTestCase {
    private static final String REALM_DN = "o=employees,ou=services,dc=example";
    private static final String USER = "iris";
    private static final Map<String, Set<String>> ACTIVE_PROFILE = Map.of("inetUserStatus", Set.of("Active"));

    private SSOToken token;
    private IdRepo repository;

    @BeforeMethod
    public void setUp() throws Exception {
        token = mock(SSOToken.class);
        repository = mock(IdRepo.class);
        when(repository.isExists(token, IdType.USER, USER)).thenReturn(true);
        when(repository.getConfiguration()).thenReturn(Map.of());

        IdRepoPluginsCache plugins = mock(IdRepoPluginsCache.class);
        Set<IdRepo> repositories = Set.of(repository);
        when(plugins.getIdRepoPlugins(REALM_DN, IdOperation.READ, IdType.USER)).thenReturn(repositories);
        when(plugins.getIdRepoPlugins(REALM_DN, IdOperation.EDIT, IdType.USER)).thenReturn(repositories);

        IdCachedServicesImpl services = Whitebox.newInstance(IdCachedServicesImpl.class);
        Whitebox.setInternalState(services, "idrepoCache", plugins, IdServicesImpl.class);
        Whitebox.setInternalState(services, "idRepoCache", CacheBuilder.newBuilder().build());
        Ticker ticker = mock(Ticker.class);
        when(ticker.read()).thenReturn(0L);
        Whitebox.setInternalState(services, "idRepoActive", new IdRepoActivityCache(100, 120, ticker));

        mockStatic(IdServicesFactory.class, ServiceManager.class, DNMapper.class,
                IdRepoAttributeValidatorManager.class, InjectorHolder.class, AMSetupServlet.class);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
        when(ServiceManager.isConfigMigratedTo70()).thenReturn(false);
        when(DNMapper.orgNameToDN(REALM_DN)).thenReturn(REALM_DN);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenReturn(false);

        IdRepoAttributeValidatorManager validatorManager = mock(IdRepoAttributeValidatorManager.class);
        when(IdRepoAttributeValidatorManager.getInstance()).thenReturn(validatorManager);
        when(validatorManager.getIdRepoAttributeValidator(REALM_DN)).thenReturn(mock(IdRepoAttributeValidator.class));
    }

    @DataProvider
    public Object[][] profileUpdateNames() {
        return new Object[][] {{USER}, {"IRIS"}};
    }

    @Test(dataProvider = "profileUpdateNames")
    public void shouldReadReactivatedUserImmediatelyAfterStoringProfile(String updateName) throws Exception {
        AtomicBoolean active = new AtomicBoolean();
        when(repository.isActive(token, IdType.USER, USER)).thenAnswer(invocation -> active.get());
        doAnswer(invocation -> {
            assertEquals(invocation.<String>getArgument(2), updateName);
            assertEquals(invocation.<Map<String, Set<String>>>getArgument(3), ACTIVE_PROFILE);
            assertFalse(invocation.<Boolean>getArgument(4));
            active.set(true);
            return null;
        }).when(repository).setAttributes(eq(token), eq(IdType.USER), anyString(), anyMap(), anyBoolean());

        AMIdentity reader = identity(USER);
        assertFalse(reader.isActive());
        assertFalse(reader.isActive());
        verify(repository).isActive(token, IdType.USER, USER);

        AMIdentity writer = identity(updateName);
        writer.setAttributes(ACTIVE_PROFILE);
        writer.store();

        assertTrue(reader.isActive(), "The first read after storing the profile should see the active status");
        verify(repository, times(2)).isActive(token, IdType.USER, USER);
    }

    @Test
    public void shouldKeepCachedActivityWhenStoringProfileFails() throws Exception {
        when(repository.isActive(token, IdType.USER, USER)).thenReturn(false);
        IdRepoException failure = new IdRepoException("Profile write failed");
        doThrow(failure).when(repository).setAttributes(eq(token), eq(IdType.USER), eq(USER), anyMap(), eq(false));

        AMIdentity user = identity(USER);
        assertFalse(user.isActive());

        user.setAttributes(ACTIVE_PROFILE);
        assertSame(expectThrows(IdRepoException.class, user::store), failure);

        assertFalse(user.isActive());
        verify(repository).isActive(token, IdType.USER, USER);
    }

    private AMIdentity identity(String name) {
        return new AMIdentity(token, name, IdType.USER, REALM_DN, null);
    }
}
