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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;

import com.iplanet.am.sdk.common.IDirectoryServices;
import com.sun.identity.shared.debug.Debug;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.testng.annotations.BeforeMethod;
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
}
