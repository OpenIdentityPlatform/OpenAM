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

package com.sun.identity.idm;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.powermock.api.mockito.PowerMockito.verifyStatic;
import static org.testng.Assert.assertSame;

import java.util.Map;
import java.util.Set;

import com.iplanet.sso.SSOToken;
import com.sun.identity.setup.AMSetupServlet;
import com.sun.identity.sm.DNMapper;
import org.forgerock.guice.core.InjectorHolder;
import org.forgerock.openam.auditors.RepoAuditor;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, DNMapper.class, InjectorHolder.class, AMSetupServlet.class})
@SuppressStaticInitializationFor("com.sun.identity.sm.DNMapper")
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*"})
public class IdentityAuditTest extends PowerMockTestCase {
    private static final String REALM = "/employees";
    private static final String REALM_DN = "o=employees,ou=services,dc=example";
    private static final String USER = "iris";
    private static final String USER_ID = "id=iris,ou=user,o=employees,ou=services,dc=example";
    private static final Map<String, Object> ATTRIBUTES = Map.of("cn", Set.of("Iris"));

    private SSOToken token;
    private IdServices services;
    private RepoAuditorFactory factory;
    private RepoAuditor auditor;

    @BeforeMethod
    public void setUp() throws Exception {
        mockStatic(IdServicesFactory.class, DNMapper.class, InjectorHolder.class, AMSetupServlet.class);
        token = mock(SSOToken.class);
        services = mock(IdServices.class);
        factory = mock(RepoAuditorFactory.class);
        auditor = mock(RepoAuditor.class);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
        when(DNMapper.orgNameToDN(REALM)).thenReturn(REALM_DN);
        when(factory.create(token, REALM_DN, USER_ID, Map.of())).thenReturn(auditor);
    }

    @Test
    public void createIdentitySkipsSetupWithoutAuditorFactory() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(null);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenThrow(new NoClassDefFoundError());

        createUser();

        verifyStatic(AMSetupServlet.class, never());
        AMSetupServlet.isCurrentConfigurationValid();
    }

    @Test
    public void createIdentitySkipsAuditDuringSetup() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(factory);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenReturn(false);

        createUser();

        verifyStatic(AMSetupServlet.class);
        AMSetupServlet.isCurrentConfigurationValid();
        verifyZeroInteractions(factory);
    }

    @Test
    public void createIdentityAuditsConfiguredServer() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(factory);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenReturn(true);

        createUser();

        verify(factory).create(token, REALM_DN, USER_ID, Map.of());
        verify(auditor).auditCreate(ATTRIBUTES);
    }

    @Test
    public void removeAttributesSkipsSetupWithoutAuditorFactory() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(null);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenThrow(new NoClassDefFoundError());

        removeUserAttribute();

        verifyStatic(AMSetupServlet.class, never());
        AMSetupServlet.isCurrentConfigurationValid();
    }

    @Test
    public void removeAttributesSkipsAuditDuringSetup() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(factory);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenReturn(false);

        removeUserAttribute();

        verifyStatic(AMSetupServlet.class);
        AMSetupServlet.isCurrentConfigurationValid();
        verifyZeroInteractions(factory);
    }

    @Test
    public void removeAttributesAuditsConfiguredServer() throws Exception {
        when(InjectorHolder.getInstance(RepoAuditorFactory.class)).thenReturn(factory);
        when(AMSetupServlet.isCurrentConfigurationValid()).thenReturn(true);

        removeUserAttribute();

        verify(factory).create(token, REALM_DN, USER_ID, Map.of());
        verify(auditor).auditRemoveAttributes(new String[] {"givenname"});
    }

    private void createUser() throws Exception {
        AMIdentity created = new AMIdentity(token, USER_ID);
        when(services.create(token, IdType.USER, USER, ATTRIBUTES, REALM_DN)).thenReturn(created);
        AMIdentityRepository repository = new AMIdentityRepository(REALM, token);

        assertSame(repository.createIdentity(IdType.USER, USER, ATTRIBUTES), created);
        verify(services).create(token, IdType.USER, USER, ATTRIBUTES, REALM_DN);
    }

    private void removeUserAttribute() throws Exception {
        AMIdentity identity = new AMIdentity(token, USER_ID);
        identity.removeAttributes(Set.of("givenname"));
        verifyZeroInteractions(services);
    }
}
