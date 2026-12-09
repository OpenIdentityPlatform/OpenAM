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
package org.forgerock.openam.idrepo.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.forgerock.openam.ldap.LDAPConstants.LDAP_USER_SEARCH_ATTR;
import static org.forgerock.opendj.ldap.controls.PersistentSearchChangeType.DELETE;
import static org.forgerock.opendj.ldap.controls.PersistentSearchChangeType.MODIFY_DN;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

import org.forgerock.openam.idrepo.ldap.psearch.DJLDAPv3PersistentSearch;
import org.forgerock.openam.sm.datalayer.providers.LdapConnectionFactoryProvider;
import org.forgerock.openam.utils.MapHelper;
import org.forgerock.opendj.ldap.Connection;
import org.forgerock.opendj.ldap.ConnectionFactory;
import org.forgerock.opendj.ldap.Connections;
import org.forgerock.opendj.ldap.DN;
import org.forgerock.opendj.ldap.LdapException;
import org.forgerock.opendj.ldap.MemoryBackend;
import org.forgerock.opendj.ldap.RequestContext;
import org.forgerock.opendj.ldap.RequestHandler;
import org.forgerock.opendj.ldap.controls.PersistentSearchChangeType;
import org.forgerock.opendj.ldap.responses.Responses;
import org.forgerock.opendj.ldap.responses.SearchResultEntry;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import com.sun.identity.idm.IdType;

public class PSearchDNCacheTest extends IdRepoTestBase {
    private static final String BASE_DN = "dc=openam,dc=openidentityplatform,dc=org";
    private static final String PEOPLE_BASE = "ou=people," + BASE_DN;
    private static final String MOVED_BASE = "ou=moved," + PEOPLE_BASE;

    private ADBackend directory;
    private TestPersistentSearch persistentSearch;

    @BeforeClass
    public void initializeRepository() throws Exception {
        Map<String, Set<String>> settings = MapHelper.readMap("/config/genericsettings.properties");
        settings.put(LDAP_USER_SEARCH_ATTR, Collections.singleton("mail"));
        idrepo.initialize(settings);
        persistentSearch = new TestPersistentSearch(settings);
        persistentSearch.addMovedOrRenamedListener(idrepo);
        persistentSearch.addListener(idRepoListener, idrepo.getSupportedTypes());
        try (ConnectionFactory factory = Connections.newInternalConnectionFactory(directory);
                Connection connection = factory.getConnection()) {
            connection.add("dn: " + MOVED_BASE, "objectClass: organizationalUnit", "ou: moved");
        }
    }

    @Override
    protected String getLDIFPath() {
        return "/ldif/generic.ldif";
    }

    @Override
    protected RequestHandler<RequestContext> decorateBackend(MemoryBackend backend) {
        directory = spy(new ADBackend(backend));
        return directory;
    }

    @Test
    public void moveAndRenameEvictOnlyLookupsForThePreviousDn() throws Exception {
        assertNotificationEvictsOnlyAffectedLookups(MODIFY_DN, "cache-move", "cn=renamed," + MOVED_BASE);
    }

    @Test
    public void moveIntoPeopleContainerRefreshesCachedMisses() throws Exception {
        String stagingBase = "ou=staging," + BASE_DN;
        String mail = "cache-move-in@example.org";
        String alternateMail = "alternate-" + mail;
        String oldDn = "cn=" + mail + "," + stagingBase;
        String newDn = "cn=" + mail + "," + PEOPLE_BASE;
        String group = "cache-unrelated-group";
        String groupDn = "cn=" + group + ",ou=groups," + BASE_DN;
        try (ConnectionFactory factory = Connections.newInternalConnectionFactory(directory);
                Connection connection = factory.getConnection()) {
            connection.add("dn: " + stagingBase, "objectClass: organizationalUnit", "ou: staging");
            addUser(connection, oldDn, mail);
            connection.add("dn: " + groupDn, "objectClass: groupOfUniqueNames", "cn: " + group,
                    "uniqueMember: " + DEMO_DN);
            assertThat(idrepo.getFullyQualifiedName(null, IdType.GROUP, group)).isEqualTo(qualified(groupDn));

            clearInvocations(directory);
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isNull();
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, alternateMail)).isNull();
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isNull();
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, alternateMail)).isNull();
            verify(directory, times(2)).handleSearch(any(), any(), any(), any(), any());

            connection.delete(oldDn);
            addUser(connection, newDn, mail);
            persistentSearch.notifyChange(MODIFY_DN, newDn, DN.valueOf(oldDn), mail);

            clearInvocations(directory);
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isEqualTo(qualified(newDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, alternateMail)).isEqualTo(qualified(newDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.GROUP, group)).isEqualTo(qualified(groupDn));
            verify(directory, times(2)).handleSearch(any(), any(), any(), any(), any());
        }
    }

    @Test
    public void deleteEvictsOnlyLookupsForTheDeletedDn() throws Exception {
        String missingUser = "cache-unrelated-miss@example.org";
        assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, missingUser)).isNull();

        assertNotificationEvictsOnlyAffectedLookups(DELETE, "cache-delete", null);

        clearInvocations(directory);
        assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, missingUser)).isNull();
        verify(directory, times(0)).handleSearch(any(), any(), any(), any(), any());
    }

    private void assertNotificationEvictsOnlyAffectedLookups(
            PersistentSearchChangeType change, String rdnValue, String newDn) throws Exception {
        String oldDn = "cn=" + rdnValue + "," + PEOPLE_BASE;
        String groupDn = "cn=" + rdnValue + ",ou=groups," + BASE_DN;
        String mail = rdnValue + "@example.org";
        String alternateMail = "alternate-" + mail;
        try (ConnectionFactory factory = Connections.newInternalConnectionFactory(directory);
                Connection connection = factory.getConnection()) {
            addUser(connection, oldDn, mail);
            connection.add("dn: " + groupDn, "objectClass: groupOfUniqueNames", "cn: " + rdnValue,
                    "uniqueMember: " + DEMO_DN);

            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isEqualTo(qualified(oldDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, alternateMail)).isEqualTo(qualified(oldDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.GROUP, rdnValue)).isEqualTo(qualified(groupDn));

            connection.delete(oldDn);
            if (change == MODIFY_DN) {
                addUser(connection, newDn, mail);
                persistentSearch.notifyChange(change, newDn, DN.valueOf("CN=" + rdnValue + "," + PEOPLE_BASE), mail);
            } else {
                persistentSearch.notifyChange(change, oldDn, null, mail);
            }

            clearInvocations(directory);
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isEqualTo(qualified(newDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, alternateMail)).isEqualTo(qualified(newDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.GROUP, rdnValue)).isEqualTo(qualified(groupDn));
            verify(directory, times(2)).handleSearch(any(), any(), any(), any(), any());
        }
    }

    @Test
    public void lookupInProgressDoesNotRecacheDnAfterNotification() throws Exception {
        String oldDn = "cn=cache-in-flight," + PEOPLE_BASE;
        String newDn = "cn=cache-in-flight," + MOVED_BASE;
        String mail = "cache-in-flight@example.org";
        try (ConnectionFactory factory = Connections.newInternalConnectionFactory(directory);
                Connection connection = factory.getConnection()) {
            addUser(connection, oldDn, mail);
            doAnswer(invocation -> {
                invocation.callRealMethod();
                // Deliver the notification after the directory has produced the old search result.
                connection.delete(oldDn);
                addUser(connection, newDn, mail);
                persistentSearch.notifyChange(MODIFY_DN, newDn, DN.valueOf(oldDn), mail);
                return null;
            }).doCallRealMethod().when(directory).handleSearch(any(), any(), any(), any(), any());

            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isEqualTo(qualified(oldDn));
            assertThat(idrepo.getFullyQualifiedName(null, IdType.USER, mail)).isEqualTo(qualified(newDn));
        }
    }

    private static void addUser(Connection connection, String dn, String mail) throws LdapException {
        String cn = DN.valueOf(dn).rdn().getFirstAVA().getAttributeValue().toString();
        connection.add("dn: " + dn, "objectClass: inetOrgPerson", "cn: " + cn, "sn: Test",
                "mail: " + mail, "mail: alternate-" + mail);
    }

    private static String qualified(String dn) {
        return dn == null ? null : "[localhost:50389]/" + dn;
    }

    private final class TestPersistentSearch extends DJLDAPv3PersistentSearch {
        private TestPersistentSearch(Map<String, Set<String>> settings) {
            super(settings, LdapConnectionFactoryProvider.wrapExistingConnectionFactory(
                    Connections.newInternalConnectionFactory(directory)));
        }

        private void notifyChange(PersistentSearchChangeType change, String dn, DN previousDn, String mail) {
            SearchResultEntry entry = Responses.newSearchResultEntry(dn);
            entry.addAttribute("mail", mail);
            getSearchResultEntryHandler().handle(entry, dn, previousDn, change);
        }
    }
}
