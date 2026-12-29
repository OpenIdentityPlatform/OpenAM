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

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.sun.identity.common.CaseInsensitiveHashSet;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.IdRepoErrorCode;
import com.sun.identity.idm.IdRepoException;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdType;
import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class FilesRepoTest {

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
        Path directory = Files.createTempDirectory("filesRepo");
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
            deleteTree(directory);
        }
    }

    @Test
    public void ambiguousCaseInsensitiveNameIsRejected() throws Exception {
        Path directory = Files.createTempDirectory("filesRepo");
        try {
            FilesRepo filesRepo = repositoryAt(directory);
            Path users = directory.resolve("user");
            Files.createFile(users.resolve("review-user"));
            try {
                Files.createFile(users.resolve("REVIEW-USER"));
            } catch (FileAlreadyExistsException e) {
                throw new SkipException("The filesystem does not allow names differing only in case");
            }
            assertLookupFails(filesRepo, "Review-User");
        } finally {
            deleteTree(directory);
        }
    }

    @DataProvider
    public Object[][] nonMatchingNames() {
        return new Object[][] {{null}, {""}, {"*"}, {"review-*"}};
    }

    @Test(dataProvider = "nonMatchingNames")
    public void singleUserDoesNotMatchMissingNamesOrPatterns(String name) throws Exception {
        Path directory = Files.createTempDirectory("filesRepo");
        try {
            FilesRepo filesRepo = repositoryAt(directory);
            createUser(filesRepo, "review-user");
            assertLookupFails(filesRepo, name);
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    public void fullyQualifiedNameIdentifiesTheUnderlyingDirectory() throws Exception {
        Path root = Files.createTempDirectory("filesRepo");
        try {
            Path firstDirectory = root.resolve("first");
            FilesRepo first = repositoryAt(firstDirectory);
            FilesRepo second = repositoryAt(root.resolve("second"));
            createUser(first, "review-user");
            createUser(second, "review-user");

            String fqn = first.getFullyQualifiedName(null, IdType.USER, "review-user");
            assertThat(second.getFullyQualifiedName(null, IdType.USER, "review-user"))
                    .isNotEqualToIgnoringCase(fqn);
            FilesRepo alias = repositoryAt(firstDirectory.resolve("."));
            assertThat(alias.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
            assertThat(fqn).doesNotContain(firstDirectory.toString());
        } finally {
            deleteTree(root);
        }
    }

    @Test
    public void registeredStoreKeepsItsRealmScopeAfterListenerRemoval() throws Exception {
        Path directory = Files.createTempDirectory("filesRepo");
        try {
            createUser(repositoryAt(directory), "review-user");
            FilesRepo first = registeredStore(directory, "o=East,dc=example");
            FilesRepo alias = registeredStore(directory.resolve("."), "o=east,dc=example");
            FilesRepo other = registeredStore(directory, "o=west,dc=example");
            String fqn = first.getFullyQualifiedName(null, IdType.USER, "review-user");

            assertThat(alias.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
            assertThat(other.getFullyQualifiedName(null, IdType.USER, "review-user")).isNotEqualToIgnoringCase(fqn);
            first.removeListener();
            assertThat(first.getFullyQualifiedName(null, IdType.USER, "review-user")).isEqualTo(fqn);
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    public void directoryAliasesShareAnIdentityOnlyWithinOneRealm() throws Exception {
        Path directory = Files.createTempDirectory("filesRepo");
        try {
            createUser(repositoryAt(directory), "review-user");
            AMIdentity first = fileIdentity("a", directory);
            AMIdentity alias = fileIdentity("a", directory.resolve("."));
            AMIdentity other = fileIdentity("b", directory.resolve("."));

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
            deleteTree(directory);
        }
    }

    @Test
    public void overlappingFileStoresKeepDistinctRealmsInEitherOrder() throws Exception {
        Path root = Files.createTempDirectory("filesRepo");
        try {
            Path x = root.resolve("x");
            Path y = root.resolve("y");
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
            deleteTree(root);
        }
    }

    private static FilesRepo registeredStore(Path directory, String realmDN) throws Exception {
        FilesRepo store = repositoryAt(directory);
        IdRepoListener listener = new IdRepoListener();
        listener.setConfigMap(Map.of("realm", realmDN, "plugin-name", "files-" + directory.getFileName()));
        store.addListener(null, listener);
        return store;
    }

    private static AMIdentity fileIdentity(String realm, Path... directories) throws Exception {
        String realmDN = "o=" + realm + ",ou=services,dc=example";
        Set<String> names = new CaseInsensitiveHashSet<>();
        for (Path directory : directories) {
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

    private static FilesRepo repositoryAt(Path directory) throws IdRepoException {
        FilesRepo filesRepo = new FilesRepo();
        filesRepo.initialize(Map.of(FilesRepo.DIRECTORY, Set.of(directory.toString())));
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

    private static void deleteTree(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                Files.delete(path);
            }
        }
    }
}
