/**
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS HEADER.
 *
 * Copyright (c) 2005 Sun Microsystems Inc. All Rights Reserved
 *
 * The contents of this file are subject to the terms
 * of the Common Development and Distribution License
 * (the License). You may not use this file except in
 * compliance with the License.
 *
 * You can obtain a copy of the License at
 * https://opensso.dev.java.net/public/CDDLv1.0.html or
 * opensso/legal/CDDLv1.0.txt
 * See the License for the specific language governing
 * permission and limitations under the License.
 *
 * When distributing Covered Code, include this CDDL
 * Header Notice in each file and include the License file
 * at opensso/legal/CDDLv1.0.txt.
 * If applicable, add the following below the CDDL Header,
 * with the fields enclosed by brackets [] replaced by
 * your own identifying information:
 * "Portions Copyrighted [year] [name of copyright owner]"
 *
 * $Id: JAXRPCUtil.java,v 1.5 2008/06/25 05:43:34 qcheng Exp $
 *
 */

/*
 * Portions Copyrighted [2011] [ForgeRock AS]
 * Portions Copyrighted 2026 3A Systems, LLC
 */
package com.sun.identity.jaxrpc;

import com.iplanet.am.util.SystemProperties;
import com.iplanet.sso.SSOToken;
import com.sun.identity.security.AdminTokenAction;
import com.sun.identity.shared.Constants;
import com.sun.identity.shared.jaxrpc.JAXRPCHelper;
import java.security.AccessController;

/**
 * Utilities for reporting SOAP service connection failures and obtaining an application SSO cookie.
 */
public class JAXRPCUtil extends JAXRPCHelper {

    /**
     * Marks the current remote server as failed if its URL is a prefix of the service URL.
     *
     * @param serviceName the full URL of the service that could not be reached
     */
    public static void serverFailed(String serviceName) {
        if (serviceName.startsWith(validRemoteURL)) {
            serverFailed = true;
        }
    }

    /**
     * Returns the application (server/agent) SSO token as an HTTP cookie string
     * ({@code <cookieName>=<tokenId>}) suitable for the {@code cookies} argument of
     * {@code SOAPClient.send(...)}. This lets the server authenticate the caller of the
     * notification-URL registration methods from the request cookie (GHSA-w858-46wv-v45w)
     * without changing the JAXRPC method contract.
     *
     * @return the SSO cookie string, or {@code null} if the app token or cookie name is
     *     unavailable (in which case no cookie is sent).
     */
    public static String getAppSSOTokenCookie() {
        try {
            SSOToken appToken = AccessController.doPrivileged(AdminTokenAction.getInstance());
            if (appToken == null) {
                return null;
            }
            String cookieName = SystemProperties.get(Constants.AM_COOKIE_NAME);
            if (cookieName == null || cookieName.isEmpty()) {
                return null;
            }
            return cookieName + "=" + appToken.getTokenID().toString();
        } catch (Throwable t) {
            if (debug.warningEnabled()) {
                debug.warning("JAXRPCUtil.getAppSSOTokenCookie: unable to obtain app token", t);
            }
            return null;
        }
    }
}
