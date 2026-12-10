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

package com.sun.identity.jaxrpc;

import com.sun.identity.federation.services.FSAssertionManagerIF;
import com.sun.identity.liberty.ws.security.SecurityTokenManagerIF;
import com.sun.identity.saml.AssertionManagerIF;
import com.sun.identity.shared.jaxrpc.GoldenReplay;
import com.sun.identity.shared.jaxrpc.golden.GoldenCase;
import com.sun.identity.shared.jaxrpc.golden.GoldenCases;
import com.sun.liberty.jaxrpc.LibertyManagerIF;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class FederationSOAPRPCGoldenReplayTest extends GoldenReplay {
    @DataProvider
    public Object[][] federationCases() throws Exception {
        return cases(47, GoldenCases::forInterface, LibertyManagerIF.class, AssertionManagerIF.class,
                FSAssertionManagerIF.class, SecurityTokenManagerIF.class);
    }

    @Test(dataProvider = "federationCases")
    public void replaysRecordedRiResponse(GoldenCase golden, int status) throws Exception {
        assertReplays(golden, status);
    }
}
