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

import com.sun.identity.shared.debug.Debug;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.rmi.RemoteException;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Dispatches SOAP 1.1 RPC requests to one configured endpoint. */
public final class SOAPRPCDispatcher {

    private static final Debug DEBUG = Debug.getInstance("amJAXRPC");
    private static final int SUCCESS_STATUS = 200;
    private static final int FAULT_STATUS = 500;
    private static final int MAX_LOG_LENGTH = 200;
    private static final Pattern UNSAFE_FOR_LOG = Pattern.compile("[\\p{Cntrl}\\u0085\\u2028\\u2029]");
    private static final Map<Class<?>, Class<?>> WIRE_TYPES = Map.of(
            String.class, String.class, int.class, Integer.class, boolean.class, Boolean.class,
            Set.class, Set.class, List.class, LinkedList.class, LinkedList.class, LinkedList.class,
            Map.class, Map.class);

    private final String endpointName;
    private final Object target;
    private final Map<String, Method> operations;
    private final String envelope;

    /**
     * Creates a dispatcher bound to an endpoint interface and its implementation.
     *
     * @throws IllegalArgumentException if the target does not implement the interface
     *         or the interface has ambiguous operation names
     */
    public SOAPRPCDispatcher(Class<?> endpointInterface, Object target) {
        if (endpointInterface == null || !endpointInterface.isInterface() || !endpointInterface.isInstance(target)) {
            throw new IllegalArgumentException("The target must implement the configured SOAP-RPC interface");
        }
        Map<String, Method> methods = new HashMap<>();
        for (Method method : endpointInterface.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) && methods.putIfAbsent(method.getName(), method) != null) {
                throw new IllegalArgumentException("Ambiguous SOAP-RPC operation: " + method.getName());
            }
        }
        this.endpointName = endpointInterface.getName();
        this.target = target;
        this.operations = Map.copyOf(methods);
        this.envelope = SOAPRPCResponseWriter.envelopeFor(endpointInterface);
    }

    /** Returns the status and body for a single SOAP request. */
    public Response dispatch(InputStream request) {
        String operation = "?";
        try {
            SOAPRPCRequest decoded = SOAPRPCRequestReader.read(request);
            operation = decoded.getOperation();
            Method method = operations.get(operation);
            if (method == null) {
                throw new SOAPRPCDecodingException("unrecognized operation: {http://isp.com/wsdl}" + operation);
            }
            Object value = method.invoke(target, bind(method.getParameterTypes(), decoded));
            Class<?> returnType = method.getReturnType();
            byte[] body = returnType == void.class
                    ? SOAPRPCResponseWriter.voidResult(envelope, operation)
                    : SOAPRPCResponseWriter.result(envelope, operation, returnType, value);
            return new Response(SUCCESS_STATUS, body);
        } catch (SOAPRPCDecodingException failure) {
            String diagnostic = failure.getMessage();
            DEBUG.warning("SOAP-RPC client fault for " + endpointName + "." + forLog(operation)
                    + ": " + forLog(diagnostic));
            byte[] body = failure.isMustUnderstand()
                    ? SOAPRPCFaultWriter.mustUnderstandFault(envelope, diagnostic)
                    : SOAPRPCFaultWriter.clientFault(envelope, diagnostic);
            return new Response(FAULT_STATUS, body);
        } catch (InvocationTargetException failure) {
            return targetFailure(operations.get(operation), failure.getCause());
        } catch (SOAPRPCEncodingException | IllegalAccessException | RuntimeException failure) {
            return serverFault(failure);
        }
    }

    private static Object[] bind(Class<?>[] parameterTypes, SOAPRPCRequest request)
            throws SOAPRPCDecodingException {
        for (int position : request.getPositions()) {
            if (position > parameterTypes.length) {
                throw new SOAPRPCDecodingException("unexpected argument " + position);
            }
        }
        Object[] arguments = new Object[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            arguments[i] = bindArgument(parameterTypes[i], request.getArgument(i + 1), i + 1);
        }
        return arguments;
    }

    private static Object bindArgument(Class<?> type, Object value, int position)
            throws SOAPRPCDecodingException {
        if (value == null && !type.isPrimitive()) {
            return null;
        }
        Class<?> wireType = WIRE_TYPES.get(type);
        if (wireType == null) {
            throw new SOAPRPCDecodingException("unsupported parameter type " + type.getName());
        }
        if (value == null) {
            return type == int.class ? Integer.valueOf(0) : Boolean.FALSE;
        }
        if (!wireType.isInstance(value)) {
            throw new SOAPRPCDecodingException("argument " + position + ": expected " + type.getName());
        }
        return value;
    }

    private Response targetFailure(Method method, Throwable failure) {
        if (failure instanceof Exception) {
            for (Class<?> type : method.getExceptionTypes()) {
                if (type == RemoteException.class || !type.isInstance(failure)) {
                    continue;
                }
                if (!SOAPRPCFaultWriter.isDeclarable(type)) {
                    break;
                }
                try {
                    byte[] body = SOAPRPCFaultWriter.declaredFault(
                            envelope, type.asSubclass(Exception.class), (Exception) failure);
                    return new Response(FAULT_STATUS, body);
                } catch (SOAPRPCEncodingException | RuntimeException encodingFailure) {
                    return serverFault(encodingFailure);
                }
            }
        }
        return serverFault(failure);
    }

    private Response serverFault(Throwable failure) {
        if (failure instanceof VirtualMachineError) {
            throw (VirtualMachineError) failure;
        }
        DEBUG.error("SOAP-RPC server fault for " + endpointName, failure);
        return new Response(FAULT_STATUS, SOAPRPCFaultWriter.serverFault(envelope));
    }

    static String forLog(String text) {
        if (text == null) {
            return "null";
        }
        if (text.length() > MAX_LOG_LENGTH) {
            int end = Character.isHighSurrogate(text.charAt(MAX_LOG_LENGTH - 1))
                    ? MAX_LOG_LENGTH - 1 : MAX_LOG_LENGTH;
            text = text.substring(0, end) + "...";
        }
        return UNSAFE_FOR_LOG.matcher(text).replaceAll("_");
    }

    /** Status and serialized body for a single dispatch. */
    public static final class Response {
        private final int status;
        private final byte[] body;

        private Response(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }

        public int getStatus() {
            return status;
        }

        public byte[] getBody() {
            return body;
        }
    }
}
