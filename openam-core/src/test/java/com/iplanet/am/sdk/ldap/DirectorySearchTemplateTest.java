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

import java.util.Collections;

import com.iplanet.am.sdk.AMObject;
import com.iplanet.ums.CreationTemplate;
import com.iplanet.ums.SearchTemplate;
import com.iplanet.ums.TemplateManager;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.sm.SMSEntry;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

@PrepareForTest({TemplateManager.class, SMSEntry.class, ComplianceServicesImpl.class})
@SuppressStaticInitializationFor({
    "com.iplanet.am.sdk.ldap.CommonUtils",
    "com.iplanet.am.sdk.ldap.ComplianceServicesImpl",
    "com.sun.identity.sm.SMSEntry"
})
public class DirectorySearchTemplateTest extends PowerMockTestCase {

    private TemplateManager templates;

    @BeforeMethod
    public void setUp() throws Exception {
        CommonUtils.debug = mock(Debug.class);
        CommonUtils.creationtemplateMap = Collections.emptyMap();
        CommonUtils.searchtemplateMap = Collections.emptyMap();
        mockStatic(TemplateManager.class, SMSEntry.class, ComplianceServicesImpl.class);
        when(SMSEntry.getAMSdkBaseDN()).thenReturn("dc=example,dc=org");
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
}
