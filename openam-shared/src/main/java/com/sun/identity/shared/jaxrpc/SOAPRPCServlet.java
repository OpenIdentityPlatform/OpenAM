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
package com.sun.identity.shared.jaxrpc;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.sun.identity.shared.debug.Debug;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.stream.Collectors.joining;
import static jakarta.servlet.http.HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
import static jakarta.servlet.http.HttpServletResponse.SC_NOT_FOUND;
import static jakarta.servlet.http.HttpServletResponse.SC_OK;
import static jakarta.servlet.http.HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE;

/** Serves configured SOAP 1.1 RPC/encoded endpoints. */
public class SOAPRPCServlet extends HttpServlet {
    /** Whitespace-separated triplets of route name, endpoint interface and implementation class. */
    public static final String ENDPOINTS_PARAM = "endpoints";

    private static final Debug DEBUG = Debug.getInstance("amJAXRPC");
    private static final String SOAP_MEDIA_TYPE = "text/xml";
    private static final String SOAP_CONTENT_TYPE = SOAP_MEDIA_TYPE + "; charset=utf-8";
    private Map<String, Endpoint> routes = Collections.emptyMap();

    @Override
    public void init() throws ServletException {
        String spec = getInitParameter(ENDPOINTS_PARAM);
        if (spec == null || spec.isBlank()) {
            throw invalidConfiguration("expected at least one endpoint triplet", null);
        }
        String[] fields = spec.trim().split("\\s+");
        if (fields.length % 3 != 0) {
            throw invalidConfiguration("expected endpoint triplets", null);
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = SOAPRPCServlet.class.getClassLoader();
        }
        Map<String, Endpoint> configured = new LinkedHashMap<>();
        for (int i = 0; i < fields.length; i += 3) {
            String name = fields[i];
            if (!name.matches("[A-Za-z][A-Za-z0-9_-]*") || configured.containsKey("/" + name)) {
                throw invalidConfiguration("invalid or duplicate route " + name, null);
            }
            try {
                Class<?> endpoint = Class.forName(fields[i + 1], false, loader);
                Class<?> implementation = Class.forName(fields[i + 2], false, loader);
                int modifiers = implementation.getModifiers();
                if (!endpoint.isInterface() || !endpoint.isAssignableFrom(implementation)
                        || !Modifier.isPublic(modifiers) || Modifier.isAbstract(modifiers)) {
                    throw invalidConfiguration("invalid endpoint types for " + name, null);
                }
                configured.put("/" + name, new Endpoint(name, endpoint, implementation.getConstructor()));
            } catch (ReflectiveOperationException | LinkageError failure) {
                throw invalidConfiguration("cannot resolve endpoint " + name, failure);
            }
        }
        routes = Collections.unmodifiableMap(configured);
    }

    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response) throws ServletException {
        String path = request.getPathInfo();
        Endpoint endpoint = routes.get(path);
        if (endpoint == null) {
            notFound(response);
            return;
        }
        String mediaType = StringUtils.substringBefore(request.getContentType(), ';');
        if (mediaType == null || !SOAP_MEDIA_TYPE.equalsIgnoreCase(mediaType.trim())) {
            response.setStatus(SC_UNSUPPORTED_MEDIA_TYPE);
            return;
        }

        SOAPRPCDispatcher dispatcher;
        try {
            dispatcher = endpoint.dispatcher();
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof VirtualMachineError) {
                throw (VirtualMachineError) cause;
            }
            if (cause instanceof ThreadDeath) {
                throw (ThreadDeath) cause;
            }
            DEBUG.error("Cannot initialize SOAP-RPC route " + path, failure);
            write(response, SC_INTERNAL_SERVER_ERROR, SOAP_CONTENT_TYPE,
                    SOAPRPCFaultWriter.serverFault(SOAPRPCResponseWriter.envelopeFor(endpoint.type)));
            return;
        }

        try {
            SOAPRPCDispatcher.Response result = dispatcher.dispatch(request.getInputStream());
            write(response, result.getStatus(), SOAP_CONTENT_TYPE, result.getBody());
        } catch (IOException failure) {
            throw new ServletException(failure);
        }
    }

    @Override
    public void doGet(HttpServletRequest request, HttpServletResponse response) throws ServletException {
        String path = request.getPathInfo();
        boolean root = path == null || path.isEmpty() || "/".equals(path);
        Endpoint endpoint = routes.get(path);
        if ("wsdl".equalsIgnoreCase(request.getQueryString()) || (!root && endpoint == null)) {
            notFound(response);
            return;
        }
        String status = root ? routes.values().stream().map(Endpoint::activeStatus).collect(joining("<br>"))
                : endpoint.activeStatus();
        write(response, SC_OK, "text/html; charset=utf-8",
                ("<html><body>" + status + "</body></html>").getBytes(UTF_8));
    }

    private ServletException invalidConfiguration(String reason, Throwable cause) {
        return new ServletException(getServletName() + " " + ENDPOINTS_PARAM + ": " + reason, cause);
    }

    private static void notFound(HttpServletResponse response) throws ServletException {
        try {
            response.sendError(SC_NOT_FOUND);
        } catch (IOException failure) {
            throw new ServletException(failure);
        }
    }

    private static void write(HttpServletResponse response, int status, String type, byte[] body)
            throws ServletException {
        response.setStatus(status);
        response.setContentType(type);
        try {
            response.getOutputStream().write(body);
        } catch (IOException failure) {
            throw new ServletException(failure);
        }
    }

    private static final class Endpoint {
        private final String name;
        private final Class<?> type;
        private final Constructor<?> constructor;
        private SOAPRPCDispatcher dispatcher;

        private Endpoint(String name, Class<?> type, Constructor<?> constructor) {
            this.name = name;
            this.type = type;
            this.constructor = constructor;
        }

        private String activeStatus() {
            return name + ": ACTIVE";
        }

        private synchronized SOAPRPCDispatcher dispatcher() throws ReflectiveOperationException {
            if (dispatcher == null) {
                dispatcher = new SOAPRPCDispatcher(type, constructor.newInstance());
            }
            return dispatcher;
        }
    }
}
