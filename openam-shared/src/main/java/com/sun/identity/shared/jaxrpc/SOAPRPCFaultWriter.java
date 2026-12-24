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

import static java.nio.charset.StandardCharsets.UTF_8;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Writes SOAP 1.1 faults for the legacy RPC/encoded endpoints. */
public final class SOAPRPCFaultWriter {
    private static final Field ERROR_CODE = new Field("errorCode", "getErrorCode", Kind.STRING);
    private static final Field MESSAGE_ARGS = new Field("messageArgs", "getMessageArgs", Kind.OBJECT_ARRAY);
    private static final Field BUNDLE = new Field("resourceBundleName", "getResourceBundleName", Kind.STRING);
    private static final Field MESSAGE = new Field("message", "getMessage", Kind.STRING);
    private static final Field NIL_MESSAGE = new Field("message", "getMessage", Kind.NIL_STRING);

    private static final Map<String, List<Field>> DETAIL_FIELDS = Map.of(
            "com.sun.identity.sm.SMSException", List.of(
                    ERROR_CODE, MESSAGE_ARGS, BUNDLE,
                    new Field("exceptionCode", "getExceptionCode", Kind.INT), MESSAGE),
            "com.iplanet.sso.SSOException", List.of(
                    ERROR_CODE, MESSAGE_ARGS, BUNDLE,
                    new Field("l10NMessage", "getL10NMessage", Kind.STRING), MESSAGE),
            "com.iplanet.am.sdk.remote.AMRemoteException", List.of(
                    new Field("LDAPErrorCode", "getLDAPErrorCode", Kind.INT), ERROR_CODE,
                    new Field("messageArgs", "getMessageArgs", Kind.STRING_ARRAY), MESSAGE),
            "com.sun.identity.entity.EntityException", List.of(
                    new Field("LDAPErrorCode", "getLDAPErrorCode", Kind.STRING), ERROR_CODE, MESSAGE_ARGS, MESSAGE),
            "com.sun.identity.idm.IdRepoException", List.of(
                    ERROR_CODE, MESSAGE_ARGS, BUNDLE,
                    new Field("LDAPErrorCode", "getLDAPErrorCode", Kind.STRING),
                    new Field("constraintViolationDetails", "getConstraintViolationDetails", Kind.STRING),
                    new Field("ldapErrorIntCode", "getLdapErrorIntCode", Kind.INT), MESSAGE),
            "com.sun.identity.saml.common.SAMLException", List.of(ERROR_CODE, MESSAGE_ARGS, BUNDLE, MESSAGE),
            "com.sun.identity.federation.common.FSRemoteException", List.of(NIL_MESSAGE),
            "com.sun.identity.liberty.ws.security.SecurityTokenException", List.of(NIL_MESSAGE));

    private SOAPRPCFaultWriter() {
    }

    /** Returns whether the writer has an RI detail layout for this declared type. */
    public static boolean isDeclarable(Class<?> exceptionType) {
        return DETAIL_FIELDS.containsKey(exceptionType.getName());
    }

    static Set<String> declarableClassNames() {
        return DETAIL_FIELDS.keySet();
    }

    /**
     * Writes a fault using the exception type declared by the endpoint operation.
     *
     * @param envelope the opening envelope from {@link SOAPRPCResponseWriter#envelopeFor(Class)}
     * @param declaredType the declared exception type selected by the caller
     * @param exception the thrown instance, which may be a subclass of the declared type
     * @return the complete UTF-8 fault body
     * @throws IllegalArgumentException if the exception does not match its declared type
     * @throws SOAPRPCEncodingException if the type, a getter, or a field value cannot be encoded
     */
    public static byte[] declaredFault(String envelope, Class<? extends Exception> declaredType,
            Exception exception) throws SOAPRPCEncodingException {
        if (!declaredType.isInstance(exception)) {
            throw new IllegalArgumentException("Exception is not an instance of " + declaredType.getName());
        }
        List<Field> fields = DETAIL_FIELDS.get(declaredType.getName());
        if (fields == null) {
            throw new SOAPRPCEncodingException("Unsupported declared fault type " + declaredType.getName());
        }

        String simpleName = declaredType.getSimpleName();
        StringBuilder xml = new StringBuilder(envelope)
                .append("<env:Body><env:Fault xsi:type=\"env:Fault\"><faultcode>env:Server</faultcode>")
                .append("<faultstring>").append(declaredType.getName()).append("</faultstring>")
                .append("<detail><ans1:").append(simpleName).append(SOAPRPCResponseWriter.RESPONSE_NAMESPACE)
                .append(" xsi:type=\"ns0:").append(simpleName).append("\">");
        StringBuilder arrays = new StringBuilder();
        int arrayCount = 0;
        for (Field field : fields) {
            Object value = read(declaredType, field, exception);
            switch (field.kind) {
            case STRING:
                if (value != null) {
                    appendString(xml, field.name, (String) value);
                }
                break;
            case NIL_STRING:
                appendString(xml, field.name, (String) value);
                break;
            case INT:
                xml.append('<').append(field.name).append(" xsi:type=\"xsd:int\">").append(value)
                        .append("</").append(field.name).append('>');
                break;
            case OBJECT_ARRAY:
            case STRING_ARRAY:
                if (value != null) {
                    String id = "ID" + ++arrayCount;
                    xml.append('<').append(field.name).append(" href=\"#").append(id).append("\"/>");
                    appendArray(arrays, id, (Object[]) value, field.kind == Kind.STRING_ARRAY, envelope);
                }
                break;
            }
        }
        return xml.append("</ans1:").append(simpleName).append("></detail></env:Fault>")
                .append(arrays).append(SOAPRPCResponseWriter.BODY_END).toString().getBytes(UTF_8);
    }

    /** Writes a client fault using the supplied diagnostic as XML text. */
    public static byte[] clientFault(String envelope, String faultString) {
        return simpleFault(envelope, "env:Client", faultString);
    }

    static byte[] mustUnderstandFault(String envelope, String faultString) {
        return simpleFault(envelope, "env:MustUnderstand", faultString);
    }

    /** Writes a generic server fault for an unexpected failure. */
    public static byte[] serverFault(String envelope) {
        return simpleFault(envelope, "env:Server", "Internal Server Error");
    }

    private static byte[] simpleFault(String envelope, String code, String message) {
        return new StringBuilder(envelope)
                .append("<env:Body><env:Fault><faultcode>").append(code).append("</faultcode>")
                .append("<faultstring>").append(SOAPRPCResponseWriter.escape(message))
                .append("</faultstring></env:Fault>").append(SOAPRPCResponseWriter.BODY_END)
                .toString().getBytes(UTF_8);
    }

    private static Object read(Class<?> declaredType, Field field, Exception exception)
            throws SOAPRPCEncodingException {
        String getterName = declaredType.getName() + "." + field.getter;
        try {
            Method getter = declaredType.getMethod(field.getter);
            if (getter.getReturnType() != field.kind.type) {
                throw new SOAPRPCEncodingException(
                        "Unexpected return type for " + getterName + ", expected " + field.kind.type.getTypeName());
            }
            return getter.invoke(exception);
        } catch (NoSuchMethodException | IllegalAccessException | SecurityException e) {
            throw getterFailure(getterName, e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof VirtualMachineError) {
                throw (VirtualMachineError) cause;
            }
            throw getterFailure(getterName, cause);
        }
    }

    private static SOAPRPCEncodingException getterFailure(String getterName, Throwable cause) {
        SOAPRPCEncodingException failure =
                new SOAPRPCEncodingException("Cannot read fault field through " + getterName);
        failure.initCause(cause);
        return failure;
    }

    private static void appendString(StringBuilder xml, String name, String value) {
        xml.append('<').append(name).append(" xsi:type=\"xsd:string\"");
        if (value == null) {
            xml.append(" xsi:nil=\"1\"/>");
        } else {
            xml.append('>').append(SOAPRPCResponseWriter.escape(value)).append("</").append(name).append('>');
        }
    }

    private static void appendArray(StringBuilder xml, String id, Object[] items, boolean strings, String envelope)
            throws SOAPRPCEncodingException {
        String name = strings ? "ns0:ArrayOfstring" : "ns0:ArrayOfanyType";
        String type = strings ? "xsd:string" : "xsd:anyType";
        xml.append('<').append(name).append(" id=\"").append(id)
                .append("\" xsi:type=\"enc:Array\" enc:arrayType=\"").append(type)
                .append('[').append(items.length).append("]\"");
        if (items.length == 0) {
            xml.append("/>");
            return;
        }

        xml.append('>');
        for (Object item : items) {
            if (strings) {
                appendString(xml, "item", (String) item);
            } else {
                SOAPRPCResponseWriter.appendNestedValue(xml, "item", item, envelope);
            }
        }
        xml.append("</").append(name).append('>');
    }

    private enum Kind {
        STRING(String.class),
        NIL_STRING(String.class),
        INT(int.class),
        OBJECT_ARRAY(Object[].class),
        STRING_ARRAY(String[].class);

        private final Class<?> type;

        Kind(Class<?> type) {
            this.type = type;
        }
    }

    private static final class Field {
        private final String name;
        private final String getter;
        private final Kind kind;

        private Field(String name, String getter, Kind kind) {
            this.name = name;
            this.getter = getter;
            this.kind = kind;
        }
    }
}
