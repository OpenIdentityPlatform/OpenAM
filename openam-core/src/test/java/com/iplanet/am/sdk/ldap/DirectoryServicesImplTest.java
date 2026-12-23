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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.powermock.api.mockito.PowerMockito.mockStatic;
import static org.testng.Assert.assertEquals;

import java.util.Map;
import java.util.Set;

import com.iplanet.am.sdk.AMSearchResults;
import com.iplanet.services.ldap.Attr;
import com.iplanet.services.ldap.AttrSet;
import com.iplanet.sso.SSOToken;
import com.iplanet.ums.Guid;
import com.iplanet.ums.PersistentObject;
import com.iplanet.ums.SearchControl;
import com.iplanet.ums.SearchResults;
import com.iplanet.ums.UMSObject;
import com.sun.identity.shared.debug.Debug;
import org.mockito.ArgumentCaptor;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.core.classloader.annotations.SuppressStaticInitializationFor;
import org.powermock.modules.testng.PowerMockTestCase;
import org.powermock.reflect.Whitebox;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

@PrepareForTest(UMSObject.class)
// Loading managed object definitions requires a running server.
@SuppressStaticInitializationFor("com.iplanet.am.sdk.ldap.CommonUtils")
public class DirectoryServicesImplTest extends PowerMockTestCase {

    private static final String FILTER = "(cn=Example)";

    @DataProvider
    public Object[][] returnAttributes() {
        Map<String, Set<String>> both = Map.of("cn", Set.of("Example"), "description", Set.of("Sample"));
        Map<String, Set<String>> cn = Map.of("cn", Set.of("Example"));
        return new Object[][] {
            {true, null, true, both},
            {true, null, false, Map.of()},
            {true, new String[] {"cn"}, true, both},
            {true, new String[] {"cn"}, false, cn},
            {true, new String[] {"description"}, false, Map.of("description", Set.of("Sample"))},
            {true, new String[0], true, both},
            {true, new String[0], false, Map.of()},
            {false, null, true, both},
            {false, null, false, Map.of()},
            {false, new String[] {"cn"}, true, both},
            {false, new String[] {"cn"}, false, cn},
            {false, new String[0], true, both},
            {false, new String[0], false, Map.of()}
        };
    }

    @Test(dataProvider = "returnAttributes")
    public void searchShouldRespectReturnAll(boolean sorted, String[] attributes, boolean returnAll,
            Map<String, Set<String>> expected) throws Exception {
        CommonUtils.debug = mock(Debug.class);
        DirectoryServicesImpl directory = Whitebox.newInstance(DirectoryServicesImpl.class);
        SSOToken token = mock(SSOToken.class);
        when(token.getProperty("Locale")).thenReturn("en_US");

        PersistentObject container = mock(PersistentObject.class);
        mockStatic(UMSObject.class);
        when(UMSObject.getObjectHandle(eq(token), any(Guid.class))).thenReturn(container);
        PersistentObject entry = new TestEntry();
        SearchResults results = mock(SearchResults.class);
        when(results.hasMoreElements()).thenReturn(true, false);
        when(results.next()).thenReturn(entry);
        when(container.search(eq(FILTER), any(SearchControl.class))).thenReturn(results);
        when(container.search(eq(FILTER), any(String[].class), any(SearchControl.class))).thenReturn(results);

        SearchControl control = new SearchControl();
        if (sorted) {
            control.setSortKeys(new String[] {"cn"});
        }
        control.setAllReturnAttributes(returnAll);
        AMSearchResults matches = directory.search(token, "dc=example,dc=org", FILTER, control, attributes);

        assertEquals(matches.getResultAttributes().get(entry.getGuid().toString()), expected);
        if (sorted) {
            ArgumentCaptor<SearchControl> forwarded = ArgumentCaptor.forClass(SearchControl.class);
            verify(container).search(eq(FILTER), any(String[].class), forwarded.capture());
            assertEquals(forwarded.getValue().isGetAllReturnAttributesEnabled(), returnAll);
        }
    }

    private static class TestEntry extends PersistentObject {
        TestEntry() {
            setGuid(new Guid("cn=Example,dc=example,dc=org"));
            setAttrSet(new AttrSet(new Attr[] {new Attr("cn", "Example"), new Attr("description", "Sample")}));
        }
    }
}
