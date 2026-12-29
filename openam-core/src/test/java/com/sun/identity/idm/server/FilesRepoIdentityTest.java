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
package com.sun.identity.idm.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.util.Files.newTemporaryFolder;
import static org.forgerock.openam.setup.TestSetupHelper.deleteDirectory;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.AMIdentityRepository;
import com.sun.identity.idm.IdOperation;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdSearchControl;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdServicesFactory;
import com.sun.identity.idm.IdType;
import com.sun.identity.idm.plugins.files.FilesRepo;
import com.sun.identity.sm.DNMapper;
import com.sun.identity.sm.ServiceManager;
import org.forgerock.opendj.ldap.DN;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, DNMapper.class, ServiceManager.class})
@SuppressStaticInitializationFor({"com.sun.identity.sm.DNMapper", "com.sun.identity.sm.ServiceManager"})
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*", "javax.xml.*", "org.w3c.*", "org.xml.*"})
public class FilesRepoIdentityTest extends PowerMockTestCase {
    private static final String REALM = "o=alpha,ou=services,dc=example";
    private static final String NAME = "hello+world";

    @DataProvider
    public Object[][] escapedNames() {
        return new Object[][] {{"#hash"}, {" leading"}, {"trailing "}, {"a\tb"}};
    }

    @Test(dataProvider = "escapedNames")
    public void parsingTheIssuedIdPreservesItsHash(String name) throws Exception {
        mockStatic(DNMapper.class);
        when(DNMapper.orgNameToDN(REALM)).thenReturn(REALM);
        AMIdentity original = new AMIdentity(null, name, IdType.USER, REALM, null);
        AMIdentity parsed = new AMIdentity(DN.valueOf(original.getUniversalId()), null);

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.hashCode()).isEqualTo(original.hashCode());
    }

    @Test
    public void parsedIdFindsTheFileSearchResultWithEitherEscaping() throws Exception {
        File directory = newTemporaryFolder();
        try {
            FilesRepo store = new FilesRepo();
            store.initialize(Map.of(FilesRepo.DIRECTORY, Set.of(directory.getAbsolutePath())));
            store.create(null, IdType.USER, NAME, Map.of("cn", Set.of(NAME)));
            IdRepoListener listener = new IdRepoListener();
            listener.setConfigMap(Map.of("realm", REALM, "plugin-name", "files"));
            store.addListener(null, listener);
            configureRealm(store);

            IdSearchControl control = new IdSearchControl();
            control.setAllReturnAttributes(true);
            AMIdentityRepository repository = new AMIdentityRepository(REALM, null);
            IdSearchResults results = repository.searchIdentities(IdType.USER, NAME, control);
            assertThat(results.getSearchResults()).hasSize(1);
            AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();
            Map<?, ?> attributes = (Map<?, ?>) results.getResultAttributes().get(found);
            assertThat(attributes.get("cn")).isEqualTo(Set.of(NAME));

            // Preserve the ID already issued by search and accept the single-escaped DN as a lookup key.
            String issuedId = "id=hello\\\\\\+world,ou=user," + REALM;
            assertThat(found.getUniversalId()).isEqualTo(issuedId);
            for (String id : List.of("id=hello\\+world,ou=user," + REALM, issuedId)) {
                AMIdentity parsed = new AMIdentity(null, id);
                assertThat(parsed).isEqualTo(found);
                assertThat(found).isEqualTo(parsed);
                assertThat(parsed.hashCode()).isEqualTo(found.hashCode());
                assertThat(results.getSearchResults().contains(parsed)).isTrue();
                assertThat(results.getResultAttributes().get(parsed)).isEqualTo(attributes);
                results.addResult(parsed, attributes);
                assertThat(results.getSearchResults()).hasSize(1);
                assertThat(results.getResultAttributes()).hasSize(1);
            }
        } finally {
            deleteDirectory(directory);
        }
    }

    private static void configureRealm(FilesRepo store) throws Exception {
        IdRepoPluginsCache plugins = mock(IdRepoPluginsCache.class);
        when(plugins.getIdRepoPlugins(REALM, IdOperation.READ, IdType.USER)).thenReturn(Set.of(store));
        IdServicesImpl services = Whitebox.newInstance(IdServicesImpl.class);
        Whitebox.setInternalState(services, "idrepoCache", plugins);
        mockStatic(IdServicesFactory.class, DNMapper.class, ServiceManager.class);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
        when(DNMapper.orgNameToDN(REALM)).thenReturn(REALM);
        when(ServiceManager.isConfigMigratedTo70()).thenReturn(false);
    }
}
