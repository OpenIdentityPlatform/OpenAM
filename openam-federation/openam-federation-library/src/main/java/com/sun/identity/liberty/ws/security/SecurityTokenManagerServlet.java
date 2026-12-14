/**
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS HEADER.
 *
 * Copyright (c) 2006 Sun Microsystems Inc. All Rights Reserved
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
 * $Id: SecurityTokenManagerServlet.java,v 1.2 2008/06/25 05:47:21 qcheng Exp $
 *
 */

/*
 * Portions Copyrighted 2013 ForgeRock, Inc.
 * Portions Copyrighted 2025-2026 3A Systems LLC.
 */

package com.sun.identity.liberty.ws.security;

import com.sun.identity.federation.common.FSUtils;
import org.forgerock.openam.utils.ClientUtils;

import com.sun.identity.shared.jaxrpc.SOAPRPCServlet;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.ServletException;

/**
 * Serves remote security token manager calls.
 */
public class SecurityTokenManagerServlet extends SOAPRPCServlet {
    
     private static String DEBUG_SUCCESS_MSG =
          "SecurityTokenManagerServlet: processing request from server: ";
     
    /**
     * Checks the request length before dispatching the request.
     *
     * @param request the <code>HttpServletRequest</code> object.
     * @param response the <code>HttpServletResponse</code> object.
     * @throws ServletException if there is an error.
     */
    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException {
        if (SecurityTokenManager.debug.messageEnabled()) {
            SecurityTokenManager.debug.message(DEBUG_SUCCESS_MSG +
            ClientUtils.getClientIPAddress(request));
        }

        FSUtils.checkHTTPRequestLength(request);

        super.doPost(request, response);
    }
}
