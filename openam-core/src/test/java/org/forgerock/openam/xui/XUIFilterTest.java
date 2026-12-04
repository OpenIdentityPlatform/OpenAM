/*
 * Copyright 2013-2015 ForgeRock AS.
 *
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
 * Portions Copyright 2025-2026 3A Systems, LLC.
 */
package org.forgerock.openam.xui;

import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.ServletContext;

import static org.assertj.core.api.Assertions.*;

import org.mockito.ArgumentCaptor;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.owasp.esapi.ESAPI;

import static org.mockito.BDDMockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.BDDMockito.when;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.sun.identity.shared.Constants;

public class XUIFilterTest {

    private static final String CONTEXT = "/context";
    private XUIFilter filter;

    @BeforeMethod
    public void setUp() {
        XUIState xuiState = mock(XUIState.class);
        when(xuiState.isXUIEnabled()).thenReturn(true);
        filter = new XUIFilter(xuiState);
        FilterConfig filterConfig = mock(FilterConfig.class);
        ServletContext servletContext = mock(ServletContext.class);
        when(filterConfig.getServletContext()).thenReturn(servletContext);
        when(servletContext.getContextPath()).thenReturn(CONTEXT);
        filter.init(filterConfig);
    }

    @Test
    public void loginRedirectsToXUIWithQuery() throws Exception {
        String pathInfo = "/UI/Login";
        String query = "locale=fr&realm=/";
        String xuiBasePath = "/XUI";
        String xuiLoginHash = "#login/";

        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse responseLogin = mock(HttpServletResponse.class);
        FilterChain filterChain = mock(FilterChain.class);

        when(request.getRequestURI()).thenReturn(pathInfo);
        when(request.getQueryString()).thenReturn(query);

        filter.doFilter(request, responseLogin, filterChain);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(responseLogin).sendRedirect(captor.capture());

        assertThat(captor.getValue()).isEqualTo(CONTEXT + xuiBasePath + "?" + query + xuiLoginHash);
    }

    @Test
    public void loginRedirectsToXUIWithCompositeAdvice() throws Exception {
        String pathInfo = "/UI/Login";
        String query = "locale=fr&realm=%2F";
        String compositeAdvice = "<Advices><AttributeValuePair><Attribute name=\"AuthLevelConditionAdvice\"/>"
                + "<Value>1</Value></AttributeValuePair></Advices>";
        String xuiBasePath = "/XUI";
        String xuiLoginHash = "#login/";

        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse responseLogin = mock(HttpServletResponse.class);
        FilterChain filterChain = mock(FilterChain.class);

        when(request.getRequestURI()).thenReturn(pathInfo);
        when(request.getQueryString()).thenReturn(query);
        when((request.getParameterMap())).thenAnswer(new Answer<Map>() {
            @Override
            public Map answer(InvocationOnMock invocation) throws Throwable {
                Map parameterMap = new LinkedHashMap<String,String[]>();
                parameterMap.put("locale", new String[]{"fr"});
                parameterMap.put("realm", new String[]{"/"});
                return parameterMap;
            }
        });
        when(request.getParameter(Constants.COMPOSITE_ADVICE)).thenReturn(compositeAdvice);

        filter.doFilter(request, responseLogin, filterChain);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(responseLogin).sendRedirect(captor.capture());
        
        query += "&authIndexType=composite_advice&authIndexValue=" + ESAPI.encoder().encodeForURL(compositeAdvice);

        assertThat(captor.getValue()).isEqualTo(CONTEXT + xuiBasePath + "?" + query + xuiLoginHash);
    }

    @Test
    public void testLogout() throws Exception {
        String xuiBasePath = "/XUI";
        String xuiLogoutHash = "#logout/";
        String logoutPath = "/UI/Logout";

        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse responseLogout = mock(HttpServletResponse.class);
        FilterChain filterChain = mock(FilterChain.class);

        when(request.getRequestURI()).thenReturn(logoutPath);
        when(request.getQueryString()).thenReturn(null);

        filter.doFilter(request, responseLogout, filterChain);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(responseLogout).sendRedirect(captor.capture());
        assertThat(captor.getValue()).isEqualTo(CONTEXT + xuiBasePath + xuiLogoutHash);
    }

    @Test
    public void logoutPreservesLongGotoAndStartupParametersInQuery() throws Exception {
        String state = "a".repeat(4300);
        String destination = "https://app.example.com/search?q=a+b&path=%2F&state=" + state + "#results";
        String encoded = "https%3A%2F%2Fapp.example.com%2Fsearch%3Fq%3Da%2Bb%26path%3D%252F%26state%3D"
                + state + "%23results";
        String query = "realm=%2Fstaff&goto=" + encoded + "&locale=fr";
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getRequestURI()).thenReturn("/UI/Logout");
        when(request.getQueryString()).thenReturn(query);
        when(request.getParameter("goto")).thenReturn(destination);

        filter.doFilter(request, response, mock(FilterChain.class));

        verify(response).sendRedirect(CONTEXT + "/XUI?" + query + "#logout/goto");
    }

    @Test
    public void logoutPreservesFormGotoAndQueryLocale() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getRequestURI()).thenReturn("/UI/Logout");
        when(request.getQueryString()).thenReturn("locale=fr");
        when(request.getParameter("goto")).thenReturn("/app/");

        filter.doFilter(request, response, mock(FilterChain.class));

        verify(response).sendRedirect(CONTEXT + "/XUI?locale=fr#logout/goto=%2Fapp%2F");
    }

    @Test
    public void testEndUserPage() throws Exception {
        String xuiBasePath = "/XUI";
        String profileHash = "#profile/";
        String endUserPath = "/idm/EndUser";

        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse responseEndUser = mock(HttpServletResponse.class);
        FilterChain filterChain = mock(FilterChain.class);

        when(request.getRequestURI()).thenReturn(endUserPath);
        when(request.getQueryString()).thenReturn(null);

        filter.doFilter(request, responseEndUser, filterChain);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(responseEndUser).sendRedirect(captor.capture());
        assertThat(captor.getValue()).isEqualTo(CONTEXT + xuiBasePath + profileHash);
    }
}
