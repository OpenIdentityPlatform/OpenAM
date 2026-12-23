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

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

public class AMSearchControlTest {

    @Test
    public void shouldKeepReturnAllAttributesLocalToEachSearch() {
        AMSearchControl first = new AMSearchControl();
        AMSearchControl second = new AMSearchControl();

        first.setAllReturnAttributes(true);

        assertTrue(first.isGetAllReturnAttributesEnabled());
        assertTrue(first.getSearchControl().isGetAllReturnAttributesEnabled());
        assertFalse(second.isGetAllReturnAttributesEnabled());
        assertFalse(second.getSearchControl().isGetAllReturnAttributesEnabled());

        second.setAllReturnAttributes(true);
        first.setAllReturnAttributes(false);

        assertFalse(first.isGetAllReturnAttributesEnabled());
        assertFalse(first.getSearchControl().isGetAllReturnAttributesEnabled());
        assertTrue(second.isGetAllReturnAttributesEnabled());
        assertTrue(second.getSearchControl().isGetAllReturnAttributesEnabled());
    }
}
