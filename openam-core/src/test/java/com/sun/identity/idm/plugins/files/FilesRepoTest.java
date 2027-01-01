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
package com.sun.identity.idm.plugins.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.util.Files.newTemporaryFolder;
import static org.forgerock.openam.setup.TestSetupHelper.deleteDirectory;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.iplanet.sso.SSOToken;
import com.sun.identity.common.CaseInsensitiveHashSet;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.AMIdentityRepository;
import com.sun.identity.idm.IdEventListener;
import com.sun.identity.idm.IdRepo;
import com.sun.identity.idm.IdRepoErrorCode;
import com.sun.identity.idm.IdRepoException;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdSearchControl;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdServicesFactory;
import com.sun.identity.idm.IdType;
import com.sun.identity.idm.IdUtils;
import com.sun.identity.idm.server.IdRepoPluginsCache;
import com.sun.identity.idm.server.IdServicesImpl;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.sm.SMSEntry;
import com.sun.identity.sm.ServiceManager;
import org.mockito.ArgumentCaptor;
import org.powermock.core.classloader.annotations.PowerMockIgnore;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({IdServicesFactory.class, ServiceManager.class})
@SuppressStaticInitializationFor({"com.sun.identity.idm.IdUtils", "com.sun.identity.sm.SMSEntry",
        "com.sun.identity.sm.ServiceManager"})
@PowerMockIgnore({"jdk.internal.reflect.*", "jakarta.servlet.*", "javax.xml.*", "org.w3c.*", "org.xml.*"})
public class FilesRepoTest extends PowerMockTestCase {

    private final FilesRepo repo = new FilesRepo();

    @Test
    public void constructFileKeepsOrdinaryNamesUnderTheTypeDirectory() throws Exception {
        File file = repo.constructFile("/var/openam/idRepo", IdType.USER, "demo.user-1");

        assertThat(file).isEqualTo(new File(new File("/var/openam/idRepo", "user"), "demo.user-1"));
    }

    @DataProvider
    public Object[][] namesEscapingTheRepository() {
        return new Object[][] {
            {"../../../etc/passwd"},
            {".."},
            {"."},
            {"x/../../y"},
            {"sub/dir"},
            {"..\\..\\x"},
            {"evil\0"},
            {"evil\r\nforged"},          // CR/LF: log-line forging and never a valid name
            {"tab\tname"},
            {""},
            {null},
        };
    }

    @Test(dataProvider = "namesEscapingTheRepository")
    public void constructFileRejectsNamesThatLeaveTheTypeDirectory(String name) {
        assertThatThrownBy(() -> repo.constructFile("/var/openam/idRepo", IdType.USER, name))
                .isInstanceOf(IdRepoException.class);
    }

    @Test
    public void fileFilterTreatsRegexMetaCharactersLiterally() {
        FilesRepo.FileRepoFileFilter filter = repo.new FileRepoFileFilter("user.1");

        assertThat(filter.accept(null, "user.1")).isTrue();
        assertThat(filter.accept(null, "userx1")).isFalse();
    }

    @Test
    public void fileFilterStillExpandsWildcards() {
        FilesRepo.FileRepoFileFilter filter = repo.new FileRepoFileFilter("us*r.1");

        assertThat(filter.accept(null, "user.1")).isTrue();
        assertThat(filter.accept(null, "USER.1")).isTrue();
        assertThat(filter.accept(null, "uSomeThingr.1")).isTrue();
        assertThat(filter.accept(null, "userx1")).isFalse();
        assertThat(repo.new FileRepoFileFilter("*").accept(null, "anything")).isTrue();
    }

    @Test
    public void fileFilterFoldsCaseBeyondAscii() {
        FilesRepo.FileRepoFileFilter filter = repo.new FileRepoFileFilter("ЖОР*");

        assertThat(filter.accept(null, "жора")).isTrue();
        assertThat(filter.accept(null, "Жора")).isTrue();
        assertThat(filter.accept(null, "жук")).isFalse();
    }

    @Test
    public void fileFilterDoesNotInterpretInjectedRegex() {
        // "(" would be a regex syntax error today; it must be a plain character.
        FilesRepo.FileRepoFileFilter filter = repo.new FileRepoFileFilter("a(b");

        assertThat(filter.accept(null, "a(b")).isTrue();
        assertThat(filter.accept(null, "ab")).isFalse();
    }

    @Test
    public void fullyQualifiedNameNeedsExactlyOneMatch() throws Exception {
        File directory = newTemporaryFolder();
        try {
            FilesRepo filesRepo = repositoryAt(directory);
            createUser(filesRepo, "review-user");
            createUser(filesRepo, "other-user");

            String fqn = filesRepo.getFullyQualifiedName(null, IdType.USER, "REVIEW-USER");
            assertThat(fqn).startsWith("files://FilesRepo/").endsWith("/user/review-user");
            assertThat(filesRepo.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
            assertThat(filesRepo.search(null, IdType.USER, "*-user", null, true, 0, 0, null)
                    .getSearchResults()).containsExactlyInAnyOrder("review-user", "other-user");
            assertLookupFails(filesRepo, "missing-user");
            assertLookupFails(filesRepo, "*-user");
        } finally {
            deleteDirectory(directory);
        }
    }

    @Test
    public void ambiguousCaseInsensitiveNameIsRejected() throws Exception {
        File directory = newTemporaryFolder();
        try {
            FilesRepo filesRepo = repositoryAt(directory);
            File users = new File(directory, "user");
            assertThat(new File(users, "review-user").createNewFile()).isTrue();
            if (!new File(users, "REVIEW-USER").createNewFile()) {
                throw new SkipException("The filesystem does not allow names differing only in case");
            }
            assertLookupFails(filesRepo, "Review-User");
        } finally {
            deleteDirectory(directory);
        }
    }

    @DataProvider
    public Object[][] nonMatchingNames() {
        return new Object[][] {{null}, {""}, {"*"}, {"review-*"}};
    }

    @Test(dataProvider = "nonMatchingNames")
    public void singleUserDoesNotMatchMissingNamesOrPatterns(String name) throws Exception {
        File directory = newTemporaryFolder();
        try {
            FilesRepo filesRepo = repositoryAt(directory);
            createUser(filesRepo, "review-user");
            assertLookupFails(filesRepo, name);
        } finally {
            deleteDirectory(directory);
        }
    }

    @Test
    public void fullyQualifiedNameIdentifiesTheUnderlyingDirectory() throws Exception {
        File root = newTemporaryFolder();
        try {
            File firstDirectory = new File(root, "first");
            FilesRepo first = repositoryAt(firstDirectory);
            FilesRepo second = repositoryAt(new File(root, "second"));
            createUser(first, "review-user");
            createUser(second, "review-user");

            String fqn = first.getFullyQualifiedName(null, IdType.USER, "review-user");
            assertThat(second.getFullyQualifiedName(null, IdType.USER, "review-user"))
                    .isNotEqualToIgnoringCase(fqn);
            FilesRepo alias = repositoryAt(new File(firstDirectory, "."));
            assertThat(alias.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
            assertThat(fqn).doesNotContain(firstDirectory.toString());
        } finally {
            deleteDirectory(root);
        }
    }

    @Test
    public void registeredStoreKeepsItsRealmScopeAfterListenerRemoval() throws Exception {
        File directory = newTemporaryFolder();
        try {
            createUser(repositoryAt(directory), "review-user");
            FilesRepo first = registeredStore(directory, "o=East,dc=example");
            FilesRepo alias = registeredStore(new File(directory, "."), "o=east,dc=example");
            FilesRepo other = registeredStore(directory, "o=west,dc=example");
            String fqn = first.getFullyQualifiedName(null, IdType.USER, "review-user");

            assertThat(alias.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
            assertThat(other.getFullyQualifiedName(null, IdType.USER, "review-user")).isNotEqualToIgnoringCase(fqn);
            first.removeListener();
            assertThat(first.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
        } finally {
            deleteDirectory(directory);
        }
    }

    @Test
    public void directoryAliasesShareAnIdentityOnlyWithinOneRealm() throws Exception {
        File directory = newTemporaryFolder();
        try {
            createUser(repositoryAt(directory), "review-user");
            AMIdentity first = fileIdentity("a", directory);
            AMIdentity alias = fileIdentity("a", new File(directory, "."));
            AMIdentity other = fileIdentity("b", new File(directory, "."));

            assertThat(first).isEqualTo(alias).isNotEqualTo(other);
            assertThat(other).isNotEqualTo(first);
            assertThat(alias.hashCode()).isEqualTo(first.hashCode());
            IdSearchResults results = new IdSearchResults(IdType.USER, first.getRealm());
            Map<String, Set<String>> attributes = Map.of("cn", Set.of("review-user"));
            results.addResult(first, attributes);
            assertThat(results.getResultAttributes().get(alias)).isEqualTo(attributes);
            assertThat(results.getResultAttributes().get(other)).isNull();
            results.addResult(alias, attributes);
            assertThat(results.getSearchResults()).hasSize(1);
            assertThat(results.getResultAttributes()).hasSize(1);
        } finally {
            deleteDirectory(directory);
        }
    }

    @Test
    public void overlappingFileStoresKeepDistinctRealmsInEitherOrder() throws Exception {
        File root = newTemporaryFolder();
        try {
            File x = new File(root, "x");
            File y = new File(root, "y");
            createUser(repositoryAt(x), "review-user");
            createUser(repositoryAt(y), "review-user");
            AMIdentity a = fileIdentity("a", x);
            AMIdentity combined = fileIdentity("combined", x, y);
            AMIdentity c = fileIdentity("c", y);

            // Use list membership to exercise equality independently of hash codes.
            for (List<AMIdentity> order : List.of(List.of(combined, a, c), List.of(a, combined, c))) {
                List<AMIdentity> distinct = new ArrayList<>();
                for (AMIdentity identity : order) {
                    if (!distinct.contains(identity)) {
                        distinct.add(identity);
                    }
                }
                assertThat(distinct).hasSize(3);
            }
            assertThat(combined).isNotEqualTo(fileIdentity("other", y, x));
        } finally {
            deleteDirectory(root);
        }
    }

    @DataProvider
    public Object[][] eventNames() {
        return new Object[][] {{"review-user"}, {"hello+world"}, {"team,abc"}, {"#hash"}};
    }

    @Test(dataProvider = "eventNames")
    public void fileEventsUseTheIdIssuedBySearch(String name) throws Exception {
        File directory = newTemporaryFolder();
        try {
            String realm = "o=alpha,ou=services,dc=example";
            FilesRepo store = registeredStore(directory, realm);
            AMIdentityRepository repository = repositoryFor(realm, store);
            IdEventListener listener = mock(IdEventListener.class);
            int handle = repository.addEventListener(listener);
            try {
                createUser(store, name);
                store.setAttributes(null, IdType.USER, name, Map.of("sn", Set.of(name)), false);
                store.removeAttributes(null, IdType.USER, name, Set.of("sn"));

                assertThat(store.getFullyQualifiedName(null, IdType.USER, name)).endsWith("/user/" + name);
                ArgumentCaptor<String> ids = ArgumentCaptor.forClass(String.class);
                verify(listener, times(3)).identityChanged(ids.capture());
                AMIdentity found = assertEventFindsSearchResult(repository, name, ids.getValue());
                assertThat(ids.getAllValues()).containsOnly(found.getUniversalId());

                File file = new File(new File(directory, "user"), name);
                FilesRepo.CacheUpdateRunnable monitor = store.new CacheUpdateRunnable(store);
                assertThat(file.setLastModified(0)).isTrue();
                monitor.run();
                verify(listener, times(4)).identityChanged(found.getUniversalId());
                store.getAttributes(null, IdType.USER, name);
                assertThat(file.delete()).isTrue();
                monitor.run();
                verify(listener).identityDeleted(found.getUniversalId());
            } finally {
                repository.removeEventListener(handle);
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
    public void normalizedEventRealmFindsTheSearchResult(Locale locale, String eventRealm) throws Exception {
        Locale original = Locale.getDefault();
        File directory = newTemporaryFolder();
        try {
            Locale.setDefault(locale);
            String normalized = "o=" + eventRealm + ",ou=services,dc=example";
            FilesRepo store = registeredStore(directory, normalized);
            AMIdentityRepository events = repositoryFor(normalized, store);
            IdEventListener listener = mock(IdEventListener.class);
            int handle = events.addEventListener(listener);
            try {
                createUser(store, "review-user");
            } finally {
                events.removeEventListener(handle);
            }
            ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
            verify(listener).identityChanged(id.capture());
            assertThat(id.getValue()).isEqualTo("id=review-user,ou=user," + normalized);
            AMIdentityRepository search = new AMIdentityRepository("/\u0130ris", null);
            AMIdentity found = assertEventFindsSearchResult(search, "review-user", id.getValue());
            assertThat(found.getRealm()).isEqualTo("o=\u0130ris,ou=services,dc=example");
        } finally {
            Locale.setDefault(original);
            deleteDirectory(directory);
        }
    }

    private static AMIdentityRepository repositoryFor(String realm, FilesRepo store) {
        // Exercise the real search merger and listener without starting the configuration store.
        mockStatic(IdServicesFactory.class, ServiceManager.class);
        when(ServiceManager.isRealmEnabled()).thenReturn(true);
        Whitebox.setInternalState(SMSEntry.class, "baseDN", "dc=example");
        Whitebox.setInternalState(SMSEntry.class, "debug", Debug.getInstance("amSMS"));
        IdUtils.supportedTypes = Set.of(IdType.USER);
        Map<String, Set<IdRepo>> stores = new HashMap<>();
        stores.put(realm, Set.of(store));
        IdRepoPluginsCache plugins = Whitebox.newInstance(IdRepoPluginsCache.class);
        Whitebox.setInternalState(plugins, "readonlyPlugins", stores);
        Whitebox.setInternalState(plugins, "idrepoPlugins", new HashMap<>());
        IdServicesImpl services = Whitebox.newInstance(IdServicesImpl.class);
        Whitebox.setInternalState(services, "idrepoCache", plugins);
        when(IdServicesFactory.getDataStoreServices()).thenReturn(services);
        return new AMIdentityRepository(realm, null);
    }

    private static AMIdentity assertEventFindsSearchResult(AMIdentityRepository repository, String name, String eventId)
            throws Exception {
        IdSearchControl control = new IdSearchControl();
        control.setAllReturnAttributes(true);
        IdSearchResults results = repository.searchIdentities(IdType.USER, name, control);
        assertThat(results.getSearchResults()).hasSize(1);
        AMIdentity found = (AMIdentity) results.getSearchResults().iterator().next();
        AMIdentity event = IdUtils.getIdentity((SSOToken) null, eventId);
        assertThat(event).isEqualTo(found);
        assertThat(found).isEqualTo(event);
        assertThat(event.hashCode()).isEqualTo(found.hashCode());
        assertThat(results.getSearchResults().contains(event)).isTrue();
        Map<?, ?> attributes = (Map<?, ?>) results.getResultAttributes().get(found);
        assertThat(attributes.get("cn")).isEqualTo(Set.of(name));
        assertThat(results.getResultAttributes().get(event)).isSameAs(attributes);
        results.addResult(event, attributes);
        assertThat(results.getSearchResults()).hasSize(1);
        assertThat(results.getResultAttributes()).hasSize(1);
        return found;
    }

    private static FilesRepo registeredStore(File directory, String realmDN) throws Exception {
        FilesRepo store = repositoryAt(directory);
        IdRepoListener listener = new IdRepoListener();
        listener.setConfigMap(Map.of("realm", realmDN, "plugin-name", "files-" + directory.getName()));
        store.addListener(null, listener);
        return store;
    }

    private static AMIdentity fileIdentity(String realm, File... directories) throws Exception {
        String realmDN = "o=" + realm + ",ou=services,dc=example";
        Set<String> names = new CaseInsensitiveHashSet<>();
        for (File directory : directories) {
            FilesRepo store = registeredStore(directory, realmDN);
            names.add(store.getFullyQualifiedName(null, IdType.USER, "review-user"));
        }
        assertThat(names).hasSize(directories.length);
        // Supply the file FQNs without starting the server's configuration store.
        return new AMIdentity(null, "id=review-user,ou=user," + realmDN) {
            @Override
            protected Set<String> getFullyQualifiedNames() {
                return names;
            }
        };
    }

    private static FilesRepo repositoryAt(File directory) throws IdRepoException {
        FilesRepo filesRepo = new FilesRepo();
        filesRepo.initialize(Map.of(FilesRepo.DIRECTORY, Set.of(directory.getAbsolutePath())));
        return filesRepo;
    }

    private static void createUser(FilesRepo filesRepo, String name) throws Exception {
        filesRepo.create(null, IdType.USER, name, Map.of("cn", Set.of(name)));
    }

    private static void assertLookupFails(FilesRepo filesRepo, String name) {
        assertThatThrownBy(() -> filesRepo.getFullyQualifiedName(null, IdType.USER, name))
                .isInstanceOfSatisfying(IdRepoException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(IdRepoErrorCode.UNABLE_FIND_ENTRY));
    }
}
