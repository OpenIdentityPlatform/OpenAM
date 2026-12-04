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

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.GregorianCalendar;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Vector;

/** Writes SOAP 1.1 RPC/encoded responses in the format recorded from the JAX-RPC RI. */
public final class SOAPRPCResponseWriter {

    static final String RESPONSE_NAMESPACE = " xmlns:ans1=\"http://isp.com/wsdl\"";
    static final String BODY_END = "</env:Body></env:Envelope>";

    private static final String INTERNAL_URI = "http://java.sun.com/jax-rpc-ri/internal";
    private static final String INTERNAL_NAMESPACE = " xmlns:ns1=\"" + INTERNAL_URI + "\"";
    private static final String ENVELOPE_WITHOUT_NS1 =
            SOAPClient.ENVELOPE.replace(INTERNAL_NAMESPACE, "");

    private SOAPRPCResponseWriter() {
    }

    /** Returns the opening envelope for the configured RPC endpoint interface. */
    public static String envelopeFor(Class<?> endpointInterface) {
        for (Method method : endpointInterface.getMethods()) {
            if (isCollectionOrMap(method.getReturnType())) {
                return SOAPClient.ENVELOPE;
            }
            for (Class<?> parameter : method.getParameterTypes()) {
                if (isCollectionOrMap(parameter)) {
                    return SOAPClient.ENVELOPE;
                }
            }
        }
        return ENVELOPE_WITHOUT_NS1;
    }

    private static boolean isCollectionOrMap(Class<?> type) {
        return Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type);
    }

    /** Writes a void response for the supplied operation name from the endpoint interface. */
    public static byte[] voidResult(String envelope, String operation) {
        return responseStart(envelope, operation)
                .append("/>").append(BODY_END).toString().getBytes(UTF_8);
    }

    /**
     * Writes a result using the RI wire format for its value and declared null type.
     *
     * @throws SOAPRPCEncodingException if the result cannot be encoded
     */
    public static byte[] result(String envelope, String operation, Class<?> returnType,
            Object value) throws SOAPRPCEncodingException {
        StringBuilder xml = responseStart(envelope, operation).append('>');
        if (value == null) {
            appendNullResult(xml, returnType);
        } else {
            validateScalarResult(returnType, value);
            if (value instanceof Boolean) {
                appendScalar(xml, "result", "xsd:boolean", value.toString());
            } else if (value instanceof String || value instanceof Integer
                    || value instanceof Map || value instanceof Set || value instanceof List) {
                appendNestedValue(xml, "result", value);
            } else {
                throw unsupportedValue(value);
            }
        }
        return xml.append("</ans1:").append(operation).append("Response>")
                .append(BODY_END).toString().getBytes(UTF_8);
    }

    private static void validateScalarResult(Class<?> returnType, Object value)
            throws SOAPRPCEncodingException {
        Class<?> scalarType = null;
        if (value instanceof String) {
            scalarType = String.class;
        } else if (value instanceof Integer) {
            scalarType = int.class;
        } else if (value instanceof Boolean) {
            scalarType = boolean.class;
        }
        if (returnType != scalarType && (scalarType != null
                || returnType == String.class || returnType == int.class || returnType == boolean.class)) {
            String declaredType = returnType == null ? "null" : returnType.getTypeName();
            throw new SOAPRPCEncodingException("Unsupported SOAP-RPC result for "
                    + declaredType + " with value type " + value.getClass().getTypeName());
        }
    }

    private static void appendNullResult(StringBuilder xml, Class<?> returnType)
            throws SOAPRPCEncodingException {
        if (returnType == String.class) {
            appendNil(xml, "result", "xsd:string");
        } else if (returnType == Map.class) {
            appendNil(xml, "result", "ns1:map");
        } else if (returnType == Set.class) {
            appendNil(xml, "result", "ns1:set");
        } else if (returnType == LinkedList.class) {
            xml.append("<result xsi:type=\"ns1:linkedList\" enc:arrayType=\"xsd:anyType[0]\" xsi:nil=\"1\"/>");
        } else {
            throw new SOAPRPCEncodingException("Unsupported SOAP-RPC null result for declared type "
                    + (returnType == null ? "null" : returnType.getName()));
        }
    }

    /**
     * Appends one nested value using a caller-supplied XML element name.
     * Discard the response buffer if encoding fails.
     */
    static void appendNestedValue(StringBuilder xml, String name, Object value)
            throws SOAPRPCEncodingException {
        appendNestedValue(xml, name, value, SOAPClient.ENVELOPE);
    }

    static void appendNestedValue(StringBuilder xml, String name, Object value, String envelope)
            throws SOAPRPCEncodingException {
        String prefix = envelope.contains(INTERNAL_NAMESPACE) ? "ns1:" : "ans2:";
        Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
        Container root = appendValue(xml, name, value, active, prefix);
        if (root == null) {
            return;
        }

        Deque<Container> containers = new ArrayDeque<>();
        containers.push(root);
        while (!containers.isEmpty()) {
            Container current = containers.peek();
            if (current.index == current.items.length) {
                xml.append("</").append(current.name).append('>');
                active.remove(containers.pop().value);
            } else {
                Container child = current.appendNextPart(xml, active, prefix);
                if (child != null) {
                    containers.push(child);
                }
            }
        }
    }

    private static Container appendValue(StringBuilder xml, String name, Object value, Set<Object> active,
            String prefix) throws SOAPRPCEncodingException {
        if (value == null) {
            appendNil(xml, name, "xsd:anyType");
        } else if (value instanceof String) {
            appendScalar(xml, name, "xsd:string", escape((String) value));
        } else if (value instanceof Integer) {
            appendScalar(xml, name, "xsd:int", value.toString());
        } else if (value instanceof Boolean) {
            appendScalar(xml, name, "enc:boolean", value.toString());
        } else if (value instanceof Long) {
            appendScalar(xml, name, "enc:long", value.toString());
        } else if (value instanceof Date) {
            appendScalar(xml, name, "enc:dateTime", formatDate((Date) value));
        } else if (value instanceof Map || value instanceof Set || value instanceof List) {
            return openContainer(xml, name, value, active, prefix);
        } else {
            throw unsupportedValue(value);
        }
        return null;
    }

    private static Container openContainer(StringBuilder xml, String name, Object value, Set<Object> active,
            String prefix) throws SOAPRPCEncodingException {
        if (!active.add(value)) {
            throw new SOAPRPCEncodingException("Cyclic SOAP-RPC collection value");
        }
        Object[] items;
        String type;
        String itemType;
        if (value instanceof Map) {
            try {
                items = ((Map<?, ?>) value).entrySet().toArray();
            } catch (StackOverflowError error) {
                // Some maps hash entry values while building their entry set.
                throw new SOAPRPCEncodingException("Stack overflow while taking SOAP-RPC map entry snapshot");
            }
            type = value instanceof TreeMap ? "treeMap" : "hashMap";
            itemType = prefix + "mapEntry";
        } else {
            Collection<?> values = (Collection<?>) value;
            items = values.toArray();
            type = sequenceType(values);
            itemType = "xsd:anyType";
        }
        xml.append('<').append(name);
        if (active.size() == 1 && "ans2:".equals(prefix)) {
            xml.append(" xmlns:ans2=\"").append(INTERNAL_URI).append('"');
        }
        xml.append(" xsi:type=\"").append(prefix).append(type)
                .append("\" enc:arrayType=\"").append(itemType).append('[').append(items.length).append("]\"");
        if (items.length == 0) {
            xml.append("/>");
            active.remove(value);
            return null;
        }
        xml.append('>');
        return new Container(name, value, items);
    }

    private enum MapEntryPart {
        KEY, VALUE, END
    }

    private static final class Container {
        private final String name;
        private final Object value;
        private final Object[] items;
        private int index;
        private MapEntryPart part = MapEntryPart.KEY;

        private Container(String name, Object value, Object[] items) {
            this.name = name;
            this.value = value;
            this.items = items;
        }

        private Container appendNextPart(StringBuilder xml, Set<Object> active, String prefix)
                throws SOAPRPCEncodingException {
            if (!(value instanceof Map)) {
                return appendValue(xml, "item", items[index++], active, prefix);
            }
            Map.Entry<?, ?> entry = (Map.Entry<?, ?>) items[index];
            switch (part) {
                case KEY:
                    xml.append("<item xsi:type=\"").append(prefix).append("mapEntry\">");
                    part = MapEntryPart.VALUE;
                    return appendValue(xml, "key", entry.getKey(), active, prefix);
                case VALUE:
                    part = MapEntryPart.END;
                    return appendValue(xml, "value", entry.getValue(), active, prefix);
                default:
                    xml.append("</item>");
                    part = MapEntryPart.KEY;
                    index++;
                    return null;
            }
        }
    }

    private static String sequenceType(Collection<?> values) {
        if (values instanceof TreeSet) {
            return "treeSet";
        }
        if (values instanceof Set) {
            return "hashSet";
        }
        if (values instanceof LinkedList) {
            return "linkedList";
        }
        if (values instanceof Vector) {
            return "vector";
        }
        return "arrayList";
    }

    private static void appendScalar(StringBuilder xml, String name, String type, String text) {
        xml.append('<').append(name).append(" xsi:type=\"").append(type).append("\">")
                .append(text).append("</").append(name).append('>');
    }

    private static void appendNil(StringBuilder xml, String name, String type) {
        xml.append('<').append(name).append(" xsi:type=\"").append(type).append("\" xsi:nil=\"1\"/>");
    }

    private static String formatDate(Date value) {
        TimeZone gmt = TimeZone.getTimeZone("GMT");
        GregorianCalendar calendar = new GregorianCalendar(gmt, Locale.US);
        calendar.setTime(value);
        boolean bc = calendar.get(Calendar.ERA) == GregorianCalendar.BC;
        if (bc) {
            calendar.set(Calendar.ERA, GregorianCalendar.AD);
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(gmt);
        return (bc ? "-" : "") + format.format(calendar.getTime());
    }

    private static SOAPRPCEncodingException unsupportedValue(Object value) {
        return new SOAPRPCEncodingException("Unsupported SOAP-RPC value class " + value.getClass().getName());
    }

    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static StringBuilder responseStart(String envelope, String operation) {
        return new StringBuilder(envelope)
                .append("<env:Body><ans1:").append(operation).append("Response")
                .append(RESPONSE_NAMESPACE);
    }
}
