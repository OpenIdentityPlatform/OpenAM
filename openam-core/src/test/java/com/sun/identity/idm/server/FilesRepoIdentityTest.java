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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.iplanet.sso.SSOToken;
import com.sun.identity.common.DNUtils;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.AMIdentityRepository;
import com.sun.identity.idm.IdEventListener;
import com.sun.identity.idm.IdRepo;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdSearchControl;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdServicesFactory;
import com.sun.identity.idm.IdType;
import com.sun.identity.idm.IdUtils;
import com.sun.identity.idm.plugins.files.FilesRepo;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.sm.DNMapper;
import com.sun.identity.sm.SMSEntry;
import com.sun.identity.sm.ServiceManager;
import org.forgerock.opendj.ldap.DN;
import org.mockito.ArgumentCaptor;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, ServiceManager.class})
@SuppressStaticInitializationFor({"com.sun.identity.sm.SMSEntry", "com.sun.identity.sm.ServiceManager",
        "com.sun.identity.idm.IdUtils"})
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*", "javax.xml.*", "org.w3c.*", "org.xml.*"})
public class FilesRepoIdentityTest extends PowerMockTestCase {
    private static final String REALM = "o=alpha,ou=services,dc=example";
    private static final String NAME = "hello+world";
    private Map<String, Set<IdRepo>> stores;

    @BeforeMethod
    public void configureRepositories() {
        // Run the real DN mapper and plugin lookup without starting the configuration store.
        mockStatic(IdServicesFactory.class, ServiceManager.class);
        when(ServiceManager.isRealmEnabled()).thenReturn(true);
        Whitebox.setInternalState(SMSEntry.class, "baseDN", "dc=example");
        Whitebox.setInternalState(SMSEntry.class, "debug", Debug.getInstance("amSMS"));
        IdUtils.supportedTypes = Set.of(IdType.USER);
        stores = new HashMap<>();
        IdRepoPluginsCache plugins = Whitebox.newInstance(IdRepoPluginsCache.class);
        Whitebox.setInternalState(plugins, "readonlyPlugins", stores);
        Whitebox.setInternalState(plugins, "idrepoPlugins", new HashMap<>());
        IdServicesImpl services = Whitebox.newInstance(IdServicesImpl.class);
        Whitebox.setInternalState(services, "idrepoCache", plugins);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
    }

    @DataProvider
    public Object[][] escapedNames() {
        return new Object[][] {{"#hash"}, {" leading"}, {"trailing "}, {"a\tb"}};
    }

    @Test(dataProvider = "escapedNames")
    public void parsingTheIssuedIdPreservesItsHash(String name) throws Exception {
        AMIdentity original = new AMIdentity(null, name, IdType.USER, REALM, null);
        AMIdentity parsed = new AMIdentity(DN.valueOf(original.getUniversalId()), null);

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.hashCode()).isEqualTo(original.hashCode());
    }

    @Test
    public void parsedIdFindsTheFileSearchResultWithEitherEscaping() throws Exception {
        File directory = newTemporaryFolder();
        try {
            FilesRepo store = registerStore(directory, REALM);
            store.create(null, IdType.USER, NAME, Map.of("cn", Set.of(NAME)));
            IdSearchResults results = search(REALM, NAME);
            AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();

            // Preserve the ID already issued by search and accept the single-escaped DN as a lookup key.
            String issuedId = "id=hello\\\\\\+world,ou=user," + REALM;
            assertThat(found.getUniversalId()).isEqualTo(issuedId);
            for (String id : List.of("id=hello\\+world,ou=user," + REALM, issuedId)) {
                assertSameResult(results, new AMIdentity(null, id), NAME);
            }
        } finally {
            deleteDirectory(directory);
        }
    }

    @DataProvider
    public Object[][] realmSpellings() {
        return new Object[][] {{Locale.US, "i\u0307ris"}, {Locale.forLanguageTag("tr-TR"), "iris"}};
    }

    @Test(dataProvider = "realmSpellings")
    public void fileEventIdFindsTheSearchResult(Locale locale, String eventRealm) throws Exception {
        Locale original = Locale.getDefault();
        File directory = newTemporaryFolder();
        try {
            Locale.setDefault(locale);
            String realm = "/\u0130ris";
            String name = "review-user";
            FilesRepo store = registerStore(directory, realm);
            String normalized = "o=" + eventRealm + ",ou=services,dc=example";
            AMIdentityRepository events = new AMIdentityRepository(normalized, null);
            IdEventListener listener = mock(IdEventListener.class);
            int handle = events.addEventListener(listener);
            try {
                store.create(null, IdType.USER, name, Map.of("cn", Set.of(name)));
            } finally {
                events.removeEventListener(handle);
            }
            ArgumentCaptor<String> event = ArgumentCaptor.forClass(String.class);
            verify(listener).identityChanged(event.capture());
            assertThat(event.getValue()).isEqualTo("id=review-user,ou=user," + normalized);

            IdSearchResults results = search(realm, name);
            AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();
            assertThat(found.getRealm()).isEqualTo("o=\u0130ris,ou=services,dc=example");
            assertSameResult(results, IdUtils.getIdentity((SSOToken) null, event.getValue()), name);
        } finally {
            Locale.setDefault(original);
            deleteDirectory(directory);
        }
    }

    @Test
    public void caseInsensitiveIdsDoNotMergeDistinctFileRealms() throws Exception {
        Locale original = Locale.getDefault();
        File directory = newTemporaryFolder();
        try {
            Locale.setDefault(Locale.US);
            String name = "review-user";
            registerStore(new File(directory, "dotted"), "/\u0130ris")
                    .create(null, IdType.USER, name, Map.of("cn", Set.of(name)));
            registerStore(new File(directory, "plain"), "/iris")
                    .create(null, IdType.USER, name, Map.of("cn", Set.of("other")));
            IdSearchResults results = search("/\u0130ris", name);
            AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();
            AMIdentity normalized = new AMIdentity(null, "id=review-user,ou=user,o=i\u0307ris,ou=services,dc=example");
            AMIdentity other = (AMIdentity) search("/iris", name).getSearchResults().iterator().next();

            assertThat(found).isEqualTo(normalized);
            assertThat(other).isNotEqualTo(normalized).isNotEqualTo(found);
            assertThat(found).isNotEqualTo(other);
            // Keep the realm in the hash even when the type and username are identical.
            assertThat(other.hashCode()).isNotEqualTo(found.hashCode());
            assertThat(results.getResultAttributes().get(other)).isNull();
        } finally {
            Locale.setDefault(original);
            deleteDirectory(directory);
        }
    }

    private FilesRepo registerStore(File directory, String realm) throws Exception {
        FilesRepo store = new FilesRepo();
        store.initialize(Map.of(FilesRepo.DIRECTORY, Set.of(directory.getAbsolutePath())));
        String normalized = DNUtils.normalizeDN(DNMapper.orgNameToDN(realm));
        IdRepoListener listener = new IdRepoListener();
        listener.setConfigMap(Map.of("realm", normalized, "plugin-name", "files"));
        store.addListener(null, listener);
        stores.put(normalized, Set.of(store));
        return store;
    }

    private static IdSearchResults search(String realm, String name) throws Exception {
        IdSearchControl control = new IdSearchControl();
        control.setAllReturnAttributes(true);
        IdSearchResults results = new AMIdentityRepository(realm, null).searchIdentities(IdType.USER, name, control);
        assertThat(results.getSearchResults()).hasSize(1);
        return results;
    }

    private static void assertSameResult(IdSearchResults results, AMIdentity parsed, String name) {
        AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();
        Map<?, ?> attributes = (Map<?, ?>) results.getResultAttributes().get(found);
        assertThat(attributes.get("cn")).isEqualTo(Set.of(name));
        assertThat(parsed).isEqualTo(found);
        assertThat(found).isEqualTo(parsed);
        assertThat(parsed.hashCode()).isEqualTo(found.hashCode());
        assertThat(results.getSearchResults().contains(parsed)).isTrue();
        assertThat(results.getResultAttributes().get(parsed)).isSameAs(attributes);
        results.addResult(parsed, attributes);
        assertThat(results.getSearchResults()).hasSize(1);
        assertThat(results.getResultAttributes()).hasSize(1);
    }
}
