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

import static java.util.concurrent.TimeUnit.MINUTES;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.security.Principal;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.security.auth.Subject;

import com.iplanet.services.naming.WebtopNaming;
import com.iplanet.sso.SSOToken;
import com.sun.identity.authentication.AuthContext.IndexType;
import com.sun.identity.authentication.service.AMAuthErrorCode;
import com.sun.identity.authentication.service.AuthD;
import com.sun.identity.authentication.service.AuthException;
import com.sun.identity.authentication.service.LoginState;
import com.sun.identity.common.DNUtils;
import com.sun.identity.common.ISLocaleContext;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.AMIdentityRepository;
import com.sun.identity.idm.IdRepo;
import com.sun.identity.idm.IdRepoListener;
import com.sun.identity.idm.IdSearchControl;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdType;
import com.sun.identity.idm.IdUtils;
import com.sun.identity.idm.RepoSearchResults;
import com.sun.identity.sm.DNMapper;
import com.sun.identity.sm.ServiceManager;
import org.forgerock.openam.utils.CrestQuery;
import org.forgerock.openam.utils.MapHelper;
import org.powermock.api.mockito.PowerMockito;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

@PrepareForTest({IdRepoListener.class, WebtopNaming.class, AuthD.class, IdUtils.class,
        DNMapper.class, ServiceManager.class})
@SuppressStaticInitializationFor({
    "com.sun.identity.authentication.service.AuthD",
    "com.sun.identity.common.ISLocaleContext",
    "com.sun.identity.idm.IdUtils",
    "com.sun.identity.sm.DNMapper",
    "com.sun.identity.sm.ServiceManager"
})
public class LoginStateLdapDnTest extends IdRepoTestBase {
    private static final String REALM_DN = "dc=example,dc=com";
    private static final String USER_DN = "CN=Jane Doe,OU=People,DC=example,DC=com";
    private static final String USER_ID = "id=jdoe,ou=user,dc=example,dc=com";
    private static final String MISSING_DN = "CN=No Profile,OU=People,DC=example,DC=com";
    private static final String INVALID_ATTEMPTS_ATTR = "sunAMAuthInvalidAttemptsData";

    private AMIdentityRepository repository;

    @BeforeClass(dependsOnMethods = "setUpSuite")
    public void configureAdStore() throws Exception {
        Map<String, Set<String>> settings = MapHelper.readMap("/config/admailsettings.properties");
        settings.put("sun-idrepo-ldapv3-config-organization_name", Set.of(REALM_DN));
        settings.put("sun-idrepo-ldapv3-config-psearchbase", Set.of(REALM_DN));
        settings.put("sun-idrepo-ldapv3-config-people-container-name", Set.of("ou"));
        settings.put("sun-idrepo-ldapv3-config-people-container-value", Set.of("People"));
        settings.put("sun-idrepo-ldapv3-config-auth-naming-attr", Set.of("sAMAccountName"));
        settings.put("sun-idrepo-ldapv3-config-users-search-attribute", Set.of("sAMAccountName"));
        idrepo.initialize(settings);
    }

    @BeforeMethod
    public void setUpLoginStateMocks() throws Exception {
        PowerMockito.mockStatic(AuthD.class, IdUtils.class, DNMapper.class);
        AuthD auth = mock(AuthD.class);
        when(AuthD.getAuth()).thenReturn(auth);
        when(DNMapper.orgNameToDN(REALM_DN)).thenReturn(REALM_DN);
        when(IdUtils.getType("user")).thenReturn(IdType.USER);

        repository = mock(AMIdentityRepository.class);
        when(repository.searchIdentities(eq(IdType.USER), any(CrestQuery.class), any(IdSearchControl.class)))
                .thenAnswer(call -> searchLdap(call.getArgument(1)));
        Whitebox.setInternalState(IdUtils.class, "specialUsers", new HashSet<>());
        PowerMockito.mockStatic(ServiceManager.class);
        when(ServiceManager.isAMSDKEnabled()).thenReturn(false);
        PowerMockito.whenNew(AMIdentityRepository.class).withArguments(REALM_DN, (SSOToken) null)
                .thenReturn(repository);
        PowerMockito.doCallRealMethod().when(IdUtils.class);
        IdUtils.getIdentity(nullable(SSOToken.class), anyString(), eq(REALM_DN));
    }

    @Override
    protected String getLDIFPath() {
        return "/ldif/ad-profile-dn.ldif";
    }

    @Test
    public void resolvesLdapDnForIgnoredProfile() throws Exception {
        assertLdapDnResolvesToUniversalId(IndexType.SERVICE, true);
    }

    @Test
    public void resolvesLdapDnForRequiredSharedProfile() throws Exception {
        assertLdapDnResolvesToUniversalId(IndexType.SERVICE, false);
    }

    @Test
    public void resolvesLdapDnForRequiredPersonalProfile() throws Exception {
        assertLdapDnResolvesToUniversalId(IndexType.USER, false);
    }

    private void assertLdapDnResolvesToUniversalId(IndexType indexType, boolean ignoreProfile) throws Exception {
        assertTrue(idrepo.authenticate(getCredentials("jdoe", "changeit")));
        LoginState state = newLoginState(repository, ignoreProfile);

        assertTrue(searchUserProfile(state, USER_DN, indexType), "Full LDAP DN should resolve to the user profile");
        assertEquals((String) Whitebox.getInternalState(state, "token"), "jdoe");
        assertEquals(state.getUserDN(), USER_DN);
        assertEquals(authenticatedIdentity(state).getUniversalId(), USER_ID);
    }

    @Test
    public void checksLockoutUsingTheResolvedUniversalId() throws Exception {
        LoginState state = newLoginState(repository, false);
        doReturn(true).when(state).isAccountLocked(USER_ID);

        AuthException exception = expectThrows(AuthException.class,
                () -> searchUserProfile(state, USER_DN, IndexType.SERVICE));

        assertEquals(exception.getErrorCode(), AMAuthErrorCode.AUTH_USER_LOCKED);
    }

    @Test
    public void checksPersistedLockoutOnTheResolvedIgnoredProfile() throws Exception {
        LoginState state = newLoginState(repository, true);
        configurePersistedLockout(state);
        assertTrue(searchUserProfile(state, USER_DN, IndexType.SERVICE));
        AMIdentity identity = authenticatedIdentity(state);
        AuthD auth = AuthD.getAuth();
        doReturn(identity).when(auth).getIdentity(IdType.USER, DNUtils.normalizeDN(USER_DN), REALM_DN);

        long lockedAt = System.currentTimeMillis();
        String counter = "<InvalidPassword><InvalidCount>1</InvalidCount>"
                + "<LastInvalidAt>" + lockedAt + "</LastInvalidAt>"
                + "<LockedoutAt>" + lockedAt + "</LockedoutAt>"
                + "<ActualLockoutDuration>" + MINUTES.toMillis(10) + "</ActualLockoutDuration></InvalidPassword>";
        doReturn(Set.of(counter)).when(identity).getAttribute(INVALID_ATTEMPTS_ATTR);

        assertTrue(isLockedOut(state));
        verify(auth, never()).getIdentity(eq(IdType.USER), anyString(), eq(REALM_DN));
    }

    @Test
    public void usesFallbackForAnIgnoredProfileOnLookupMiss() throws Exception {
        LoginState state = newLoginState(repository, true);
        configurePersistedLockout(state);
        AuthD auth = AuthD.getAuth();
        String normalizedDn = DNUtils.normalizeDN(MISSING_DN);
        when(auth.getIdentity(IdType.USER, normalizedDn, REALM_DN))
                .thenThrow(new AuthException(AMAuthErrorCode.AUTH_PROFILE_ERROR, null));

        assertTrue(searchUserProfile(state, MISSING_DN, IndexType.SERVICE));
        assertEquals(state.getUserDN(), MISSING_DN);
        assertEquals(authenticatedIdentity(state).getName(), "No Profile");
        assertFalse(isLockedOut(state));
        verify(auth).getIdentity(IdType.USER, normalizedDn, REALM_DN);
    }

    @Test
    public void rejectsDistinctLdapDnPrincipalsForAnIgnoredProfile() throws Exception {
        LoginState state = newLoginState(repository, true);
        Set<Principal> principals = new LinkedHashSet<>();
        principals.add(() -> USER_DN);
        principals.add(() -> MISSING_DN);
        Subject subject = new Subject(false, principals, Set.of(), Set.of());

        assertFalse(Whitebox.invokeMethod(state, "searchUserProfile", subject, IndexType.SERVICE, "chain"));
        verify(repository, never()).searchIdentities(eq(IdType.USER), any(CrestQuery.class),
                any(IdSearchControl.class));
    }

    @Test
    public void rejectsAMissingRequiredProfile() throws Exception {
        LoginState state = newLoginState(repository, false);

        assertFalse(searchUserProfile(state, MISSING_DN, IndexType.SERVICE));
    }

    @Test
    public void skipsDnLookupForAnOpenAmUniversalId() throws Exception {
        LoginState state = newLoginState(repository, true);
        String existingId = "ID=jdoe,ou=user,dc=example,dc=com";

        assertTrue(searchUserProfile(state, existingId, IndexType.SERVICE));
        assertTrue(authenticatedIdentity(state).getUniversalId().equalsIgnoreCase(existingId));
        verify(repository, never()).searchIdentities(eq(IdType.USER), any(CrestQuery.class),
                any(IdSearchControl.class));
    }

    private void configurePersistedLockout(LoginState state) {
        doReturn(true).when(state).getLoginFailureLockoutMode();
        doReturn(true).when(state).getLoginFailureLockoutStoreInDS();
        doReturn(1).when(state).getLoginFailureLockoutCount();
        doReturn(MINUTES.toMillis(5)).when(state).getLoginFailureLockoutTime();
        doReturn(MINUTES.toMillis(10)).when(state).getLoginFailureLockoutDuration();
        doReturn(INVALID_ATTEMPTS_ATTR).when(state).getInvalidAttemptsDataAttrName();
    }

    private boolean isLockedOut(LoginState state) throws Exception {
        Class<?> lockoutClass = Class.forName("com.sun.identity.authentication.service.AMAccountLockout");
        Object lockout = Whitebox.invokeConstructor(lockoutClass, state);
        return Whitebox.invokeMethod(lockout, "isLockedOut");
    }

    private IdSearchResults searchLdap(CrestQuery query) throws Exception {
        RepoSearchResults results = idrepo.search(null, IdType.USER, query, 0, 0, null,
                false, IdRepo.AND_MOD, null, false);
        IdSearchResults identities = new IdSearchResults(IdType.USER, REALM_DN);
        identities.setErrorCode(results.getErrorCode());
        for (Object name : results.getSearchResults()) {
            AMIdentity identity = spy(new AMIdentity(null, (String) name, IdType.USER, REALM_DN, null));
            doReturn(true).when(identity).isExists();
            doReturn(true).when(identity).isActive();
            doReturn(Set.of()).when(identity).getAttribute(anyString());
            doReturn(Map.of()).when(identity).getAttributes(anySet());
            identities.addResult(identity, Map.of());
        }
        return identities;
    }

    private LoginState newLoginState(AMIdentityRepository identityRepository, boolean ignoreProfile) {
        LoginState state = mock(LoginState.class, CALLS_REAL_METHODS);
        Whitebox.setInternalState(state, "orgDN", REALM_DN);
        Whitebox.setInternalState(state, "userEnabled", true);
        Whitebox.setInternalState(state, "ignoreUserProfile", ignoreProfile);
        Whitebox.setInternalState(state, "identityTypes", Set.of(IdType.USER.getName()));
        Whitebox.setInternalState(state, "amIdRepo", identityRepository);
        ISLocaleContext localeContext = mock(ISLocaleContext.class);
        when(localeContext.getLocale()).thenReturn(Locale.ENGLISH);
        Whitebox.setInternalState(state, "localeContext", localeContext);
        doReturn(false).when(state).isAccountLocked(nullable(String.class));
        return state;
    }

    private boolean searchUserProfile(LoginState state, String name, IndexType indexType) throws Exception {
        Principal principal = () -> name;
        Subject subject = new Subject(false, Set.of(principal), Set.of(), Set.of());
        return Whitebox.invokeMethod(state, "searchUserProfile", subject, indexType, "chain");
    }

    private AMIdentity authenticatedIdentity(LoginState state) {
        return Whitebox.getInternalState(state, "amIdentityUser");
    }
}
