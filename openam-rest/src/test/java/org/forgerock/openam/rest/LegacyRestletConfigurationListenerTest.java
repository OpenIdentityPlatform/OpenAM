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

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.net.URL;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class LegacyRestletConfigurationListenerTest {

    @DataProvider
    public Object[][] legacyXmlPresence() {
        return new Object[][] {{true}, {false}};
    }

    @Test(dataProvider = "legacyXmlPresence")
    public void shouldWarnAboutLegacyXmlAtStartupWhenPresent(boolean xmlPresent) throws Exception {
        ServletContext context = mock(ServletContext.class);
        if (xmlPresent) {
            given(context.getResource("/WEB-INF/restlet.xml")).willReturn(new URL("file:/WEB-INF/restlet.xml"));
        }
        Logger logger = Logger.getLogger(LegacyRestletConfigurationListener.class.getName());
        Handler handler = mock(Handler.class);
        logger.addHandler(handler);
        try {
            new LegacyRestletConfigurationListener().contextInitialized(new ServletContextEvent(context));

            verify(handler, times(xmlPresent ? 1 : 0)).publish(argThat(record -> Level.WARNING.equals(record.getLevel())
                    && record.getMessage().contains("/WEB-INF/restlet.xml")
                    && record.getMessage().contains("OpenAM upgrade guide")));
        } finally {
            logger.removeHandler(handler);
        }
    }
}
