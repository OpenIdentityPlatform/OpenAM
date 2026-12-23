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

package com.iplanet.am.sdk.ldap;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.util.Collections;
import java.util.Hashtable;

import com.iplanet.am.sdk.AMObject;
import com.iplanet.am.util.Cache;
import com.iplanet.services.ldap.Attr;
import com.iplanet.services.ldap.AttrSet;
import com.iplanet.ums.ConfigManagerUMS;
import com.iplanet.ums.CreationTemplate;
import com.iplanet.ums.Guid;
import com.iplanet.ums.SearchTemplate;
import com.iplanet.ums.TemplateManager;
import com.iplanet.ums.UMSException;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.sm.SMSEntry;
import org.forgerock.opendj.ldap.DN;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

@PrepareForTest({TemplateManager.class, SMSEntry.class, ComplianceServicesImpl.class})
@SuppressStaticInitializationFor({
    "com.iplanet.am.sdk.ldap.CommonUtils",
    "com.iplanet.am.sdk.ldap.ComplianceServicesImpl",
    "com.sun.identity.sm.SMSEntry"
})
public class DirectorySearchTemplateTest extends PowerMockTestCase {

    private static final String ROOT = "dc=example,dc=org";
    private static final String CHILD = "o=child," + ROOT;
    private TemplateManager templates;

    @BeforeMethod
    public void setUp() throws Exception {
        CommonUtils.debug = mock(Debug.class);
        CommonUtils.creationtemplateMap = Collections.emptyMap();
        CommonUtils.searchtemplateMap = Collections.emptyMap();
        mockStatic(TemplateManager.class, SMSEntry.class, ComplianceServicesImpl.class);
        when(SMSEntry.getAMSdkBaseDN()).thenReturn(ROOT);
        Whitebox.setInternalState(SearchFilterManager.class, "searchfilterMap", new Cache(10));
        templates = mock(TemplateManager.class);
        when(TemplateManager.getTemplateManager()).thenReturn(templates);
    }

    @Test
    public void shouldUseNullGuidForGlobalCreationTemplateAndCacheByEmptyDn() throws Exception {
        CreationTemplate user = mock(CreationTemplate.class);
        when(templates.getCreationTemplate("BasicUser", null, TemplateManager.SCOPE_ANCESTORS)).thenReturn(user);
        when(user.getNamingAttribute()).thenReturn("uid");

        assertEquals(NamingAttributeManager.getNamingAttribute(AMObject.USER), "uid");
        assertEquals(NamingAttributeManager.getNamingAttribute(AMObject.USER, ""), "uid");
    }

    @Test
    public void shouldUseNullGuidForGlobalSearchTemplateAndCacheByEmptyDn() throws Exception {
        SearchTemplate search = mock(SearchTemplate.class);
        when(templates.getSearchTemplate("BasicUserSearch", null, TemplateManager.SCOPE_TOP)).thenReturn(search);
        when(search.getSearchFilter()).thenReturn("(uid=*)");

        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(uid=*)");
        assertEquals(SearchFilterManager.getSearchFilter(AMObject.USER, ""), "(uid=*)");
    }

    @Test
    public void shouldRejectMissingLiteralNullTemplateAfterDefaultLookup() throws Exception {
        when(templates.getSearchTemplate("BasicUserSearch", null, TemplateManager.SCOPE_TOP))
                .thenReturn(new SearchTemplate("BasicUserSearch", new String[0], "objectclass=inetOrgPerson"));

        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(objectclass=inetOrgPerson)");
        expectThrows(IllegalStateException.class,
                () -> SearchFilterManager.getGlobalSearchFilter(AMObject.USER, "null"));
    }

    @Test
    public void shouldKeepDefaultFilterAfterLiteralNullTemplateLookup() throws Exception {
        when(templates.getSearchTemplate("null", null, TemplateManager.SCOPE_TOP))
                .thenReturn(new SearchTemplate("null", new String[0], "ou=Special"));
        when(templates.getSearchTemplate("BasicUserSearch", null, TemplateManager.SCOPE_TOP))
                .thenReturn(new SearchTemplate("BasicUserSearch", new String[0], "objectclass=inetOrgPerson"));

        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER, "null"), "(ou=Special)");
        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER), "(objectclass=inetOrgPerson)");
        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER, "null"), "(ou=Special)");
    }

    @Test
    public void shouldStopAtRootAndReturnNullForMissingTemplate() throws Exception {
        TemplateManager resolver = resolverWithCheckedCache(new Hashtable<>());

        assertNull(resolver.getSearchTemplate("RetiredUserSearch", null, TemplateManager.SCOPE_TOP));
    }

    @Test
    public void shouldFallBackToRootForChildOrganization() throws Exception {
        Hashtable<String, AttrSet> cache = new Hashtable<>();
        cache.put(ROOT + "/SearchTemplates/SalesSearch", new AttrSet(new Attr[] {
            new Attr("name", "SalesSearch"), new Attr("searchfilter", "ou=Sales")
        }));
        TemplateManager resolver = resolverWithCheckedCache(cache);

        SearchTemplate search = resolver.getSearchTemplate("SalesSearch", new Guid(CHILD), TemplateManager.SCOPE_TOP);
        assertEquals(search.getSearchFilter(), "ou=Sales");
    }

    // Use the real UMS lookup without connecting to the configuration store.
    private TemplateManager resolverWithCheckedCache(Hashtable<String, AttrSet> cache) {
        Cache checked = mock(Cache.class);
        when(checked.containsKey(CHILD)).thenReturn(true);
        when(checked.containsKey(ROOT)).thenReturn(true).thenThrow(new AssertionError("Repeated root lookup"));
        Whitebox.setInternalState(ConfigManagerUMS.class, "_rootDN", ROOT);
        Whitebox.setInternalState(ConfigManagerUMS.class, "_root", DN.valueOf(ROOT));
        Whitebox.setInternalState(ConfigManagerUMS.class, "_cch", cache);
        Whitebox.setInternalState(ConfigManagerUMS.class, "_checkListCache", checked);
        TemplateManager resolver = Whitebox.newInstance(TemplateManager.class);
        Whitebox.setInternalState(resolver, "m_configManager", Whitebox.newInstance(ConfigManagerUMS.class));
        return resolver;
    }

    @Test
    public void shouldRejectMissingTemplateWithoutCachingAWildcard() throws Exception {
        SearchTemplate search = new SearchTemplate("SalesSearch", new String[0], "ou=Sales");
        when(templates.getSearchTemplate("SalesSearch", null, TemplateManager.SCOPE_TOP)).thenReturn(null, search);

        IllegalStateException error = expectThrows(IllegalStateException.class,
                () -> SearchFilterManager.getGlobalSearchFilter(AMObject.USER, "SalesSearch"));
        assertTrue(error.getMessage().contains("SalesSearch"));
        assertEquals(SearchFilterManager.getGlobalSearchFilter(AMObject.USER, "SalesSearch"), "(ou=Sales)");
    }

    @Test
    public void shouldPreserveTemplateLookupFailureInsteadOfMatchingAllEntries() throws Exception {
        UMSException cause = new UMSException("Lookup failed");
        when(templates.getSearchTemplate("BasicUserSearch", null, TemplateManager.SCOPE_TOP)).thenThrow(cause);

        IllegalStateException error = expectThrows(IllegalStateException.class,
                () -> SearchFilterManager.getSearchFilterFromTemplate(AMObject.USER, null, null));
        assertEquals(error.getCause(), cause);
    }
}
