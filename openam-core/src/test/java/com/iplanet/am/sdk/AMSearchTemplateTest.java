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

package com.iplanet.am.sdk;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.util.ArrayList;
import java.util.List;

import com.iplanet.am.sdk.common.IDirectoryServices;
import com.iplanet.am.sdk.remote.RemoteServicesImpl;
import com.iplanet.am.util.Cache;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.shared.jaxrpc.SOAPClient;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest({AMDirectoryAccessFactory.class, AMStoreConnection.class, AMCompliance.class})
@SuppressStaticInitializationFor({
    "com.iplanet.am.sdk.AMCommonUtils",
    "com.iplanet.am.sdk.AMDirectoryAccessFactory",
    "com.iplanet.am.sdk.AMStoreConnection",
    "com.iplanet.am.sdk.AMCompliance"
})
public class AMSearchTemplateTest extends PowerMockTestCase {

    private static final String ORG = "ou=people,dc=example,dc=org";
    private IDirectoryServices directory;

    @BeforeMethod
    public void setUp() {
        AMCommonUtils.debug = mock(Debug.class);
        mockStatic(AMDirectoryAccessFactory.class, AMStoreConnection.class, AMCompliance.class);
        Whitebox.setInternalState(AMSearchFilterManager.class, "searchfilterMap", new Cache(10));
        directory = mock(IDirectoryServices.class);
        when(AMDirectoryAccessFactory.getDirectoryServices()).thenReturn(directory);
        when(AMStoreConnection.getAMSdkBaseDN()).thenReturn("dc=example,dc=org");
    }

    @Test
    public void shouldCacheGlobalNamingAttributeUnderEmptyDn() {
        when(directory.getNamingAttribute(AMObject.USER, null)).thenReturn("uid");
        when(directory.getNamingAttribute(AMObject.USER, ORG)).thenReturn("cn");

        assertEquals(AMNamingAttrManager.getNamingAttr(AMObject.USER), "uid");
        assertEquals(AMNamingAttrManager.getNamingAttr(AMObject.USER, ORG), "cn");
        assertEquals(AMNamingAttrManager.getNamingAttr(AMObject.USER, ""), "uid");
    }

    @Test
    public void shouldCacheGlobalSearchFilterUnderEmptyDn() {
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, null)).thenReturn("(uid=*)");
        when(directory.getSearchFilterFromTemplate(AMObject.USER, ORG, null)).thenReturn("(cn=*)");

        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(uid=*)");
        assertEquals(AMSearchFilterManager.getSearchFilter(AMObject.USER, ORG), "(cn=*)");
        assertEquals(AMSearchFilterManager.getSearchFilter(AMObject.USER, ""), "(uid=*)");
    }

    @Test
    public void shouldRejectMissingLiteralNullTemplateAfterDefaultLookup() {
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, null))
                .thenReturn("(objectclass=inetOrgPerson)");
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, "null"))
                .thenThrow(new IllegalStateException("Missing template"));

        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(objectclass=inetOrgPerson)");
        expectThrows(IllegalStateException.class,
                () -> AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER, "null"));
        verify(directory).getSearchFilterFromTemplate(AMObject.USER, null, "null");
    }

    @DataProvider
    public Object[][] namedTemplates() {
        return new Object[][] {{"SalesSearch", "(ou=Sales)"}, {"null", "(ou=Special)"}};
    }

    @Test(dataProvider = "namedTemplates")
    public void shouldSendAndCacheNamedGlobalFilterSeparatelyFromDefault(String templateName, String namedFilter) {
        List<String> requests = new ArrayList<>();
        SOAPClient client = new SOAPClient("DirectoryManagerIF") {
            @Override
            public Object send(String message, String lbCookie, String cookies) {
                requests.add(message);
                return message.contains(">" + templateName + "</String_3>")
                        ? namedFilter : "(objectclass=inetOrgPerson)";
            }
        };
        RemoteServicesImpl remote = Whitebox.newInstance(RemoteServicesImpl.class);
        Whitebox.setInternalState(remote, "client", client);
        when(AMDirectoryAccessFactory.getDirectoryServices()).thenReturn(remote);

        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER, templateName), namedFilter);
        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER, templateName), namedFilter);
        assertEquals(requests.size(), 1);
        assertFalse(requests.get(0).contains("String_2"));

        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(objectclass=inetOrgPerson)");
        assertEquals(requests.size(), 2);
        assertFalse(requests.get(1).contains("String_3"));
    }

    @Test
    public void shouldRetryWhenProviderReturnsNoFilter() {
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, "SalesSearch"))
                .thenReturn(null, "(ou=Sales)");

        IllegalStateException error = expectThrows(IllegalStateException.class,
                () -> AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER, "SalesSearch"));
        assertTrue(error.getMessage().contains("SalesSearch"));
        assertEquals(AMSearchFilterManager.getGlobalSearchFilter(AMObject.USER, "SalesSearch"), "(ou=Sales)");
    }

    @Test
    public void shouldNotRepeatFailedRootLookupInPeopleSearch() throws Exception {
        AMPeopleContainerImpl people = mock(AMPeopleContainerImpl.class, CALLS_REAL_METHODS);
        doReturn("dc=example,dc=org").when(people).getOrganizationDN();
        when(directory.getNamingAttribute(AMObject.USER, null)).thenReturn("uid");
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, "RetiredUserSearch"))
                .thenThrow(new IllegalStateException("Missing template"));

        expectThrows(IllegalStateException.class,
                () -> people.searchUsers("*", null, "RetiredUserSearch", new AMSearchControl()));
        verify(directory).getSearchFilterFromTemplate(AMObject.USER, null, "RetiredUserSearch");
    }

    @Test
    public void shouldStillUseGlobalTemplateWhenOrganizationIsUnavailable() throws Exception {
        AMPeopleContainerImpl people = mock(AMPeopleContainerImpl.class, CALLS_REAL_METHODS);
        doThrow(new AMException("Organization unavailable", "1000")).when(people).getOrganizationDN();
        when(directory.getSearchFilterFromTemplate(AMObject.USER, null, "SalesSearch")).thenReturn("(ou=Sales)");

        assertEquals(people.getSearchFilter(AMObject.USER, "SalesSearch"), "(ou=Sales)");
    }
}
