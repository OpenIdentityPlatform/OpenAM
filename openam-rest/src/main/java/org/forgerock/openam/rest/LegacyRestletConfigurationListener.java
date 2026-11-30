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

package org.forgerock.openam.rest;

import java.net.MalformedURLException;
import java.util.logging.Level;
import java.util.logging.Logger;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;

/** Warns about legacy Restlet XML routes before the OAuth2 and UMA servlets handle requests. */
public class LegacyRestletConfigurationListener implements ServletContextListener {

    private static final Logger LOGGER = Logger.getLogger(LegacyRestletConfigurationListener.class.getName());

    @Override
    public void contextInitialized(ServletContextEvent event) {
        try {
            if (event.getServletContext().getResource("/WEB-INF/restlet.xml") != null) {
                LOGGER.warning("Ignoring legacy /WEB-INF/restlet.xml for the OAuth2 and UMA endpoints. "
                        + "See the OpenAM upgrade guide to migrate custom routes.");
            }
        } catch (MalformedURLException e) {
            LOGGER.log(Level.WARNING, "Could not check for legacy /WEB-INF/restlet.xml", e);
        }
    }
}
