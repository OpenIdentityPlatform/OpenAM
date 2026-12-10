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
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.apache.commons.lang3.StringUtils;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.NamespaceSupport;

/** Reads SOAP 1.1 RPC requests from the client SDK. */
public final class SOAPRPCRequestReader {

    /** Maximum element depth, with the Envelope at depth one. */
    public static final int MAX_DEPTH = 32;

    private static final String SOAP_NS = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String SOAP_NEXT_ACTOR = "http://schemas.xmlsoap.org/soap/actor/next";
    private static final String OPERATION_NS = "http://isp.com/wsdl";
    private static final String XSD_NS = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final String XSI_NS = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final String RI_NS = "http://java.sun.com/jax-rpc-ri/internal";
    private static final Pattern PARAMETER_NAME = Pattern.compile("[A-Za-z]+_([1-9][0-9]*)");
    private static final Pattern INTEGER = Pattern.compile("[+-]?[0-9]+");
    private static final String XML_SPACE = " \t\r\n";

    private SOAPRPCRequestReader() {
    }

    public static SOAPRPCRequest read(InputStream request) throws SOAPRPCDecodingException {
        Handler handler = new Handler();
        try {
            newParser().parse(new InputSource(request), handler);
        } catch (Abort e) {
            throw e.failure;
        } catch (SAXException | IOException e) {
            String problem = e instanceof IOException ? "Request cannot be read" : "Request cannot be parsed";
            throw new SOAPRPCDecodingException(handler.values.isEmpty() ? problem
                : problem + " (parameter " + handler.position + ")");
        }
        return handler.toRequest();
    }

    private static SAXParser newParser() {
        SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            SAXParser parser = factory.newSAXParser();
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            return parser;
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Cannot configure the SOAP-RPC request parser", e);
        }
    }

    private static final class Abort extends SAXException {
        private static final long serialVersionUID = 1L;
        private final SOAPRPCDecodingException failure;

        private Abort(String message) {
            this(new SOAPRPCDecodingException(message));
        }

        private Abort(SOAPRPCDecodingException failure) {
            super(failure);
            this.failure = failure;
        }
    }

    private enum Kind {
        STRING(XSD_NS, "string"),
        INT(XSD_NS, "int"),
        BOOLEAN(XSD_NS, "boolean"),
        SET(RI_NS, "hashSet"),
        LIST(RI_NS, "linkedList"),
        MAP(RI_NS, "hashMap"),
        ENTRY(RI_NS, "mapEntry");

        private final String namespace;
        private final String wireName;

        Kind(String namespace, String wireName) {
            this.namespace = namespace;
            this.wireName = wireName;
        }
    }

    private static final class Value {
        private final String name;
        private final Kind kind;
        private StringBuilder text;
        private Collection<String> items;
        private Map<String, Object> entries;
        private String key;
        private Object value;

        private Value(String name, Kind kind) {
            this.name = name;
            this.kind = kind;
            switch (kind) {
                case STRING:
                case INT:
                case BOOLEAN:
                    text = new StringBuilder();
                    break;
                case SET:
                    items = new HashSet<>();
                    break;
                case LIST:
                    items = new LinkedList<>();
                    break;
                case MAP:
                    entries = new HashMap<>();
                    break;
                case ENTRY:
                    break;
            }
        }
    }

    private static final class Handler extends DefaultHandler {
        private int depth;
        private boolean seenHeader;
        private boolean seenBody;
        private boolean inHeader;
        private String operation;
        private final NamespaceSupport namespaces = new NamespaceSupport();
        private final Map<Integer, Object> arguments = new HashMap<>();
        private boolean prefixContextPushed;
        private int position;
        private final Deque<Value> values = new ArrayDeque<>();

        @Override
        public void startPrefixMapping(String prefix, String uri) {
            if (!prefixContextPushed) {
                namespaces.pushContext();
                prefixContextPushed = true;
            }
            namespaces.declarePrefix(prefix, uri);
        }

        @Override
        public void startElement(String uri, String localName, String qName,
                Attributes attributes) throws SAXException {
            if (!prefixContextPushed) {
                namespaces.pushContext();
            }
            prefixContextPushed = false;
            if (++depth > MAX_DEPTH) {
                throw new Abort("Element depth exceeds " + MAX_DEPTH);
            }
            if (depth == 1) {
                if (!SOAP_NS.equals(uri) || !"Envelope".equals(localName)) {
                    throw new Abort("Root element is not a SOAP 1.1 Envelope");
                }
            } else if (depth == 2) {
                startEnvelopeChild(uri, localName);
            } else if (inHeader) {
                if (depth == 3) {
                    checkHeaderEntry(attributes);
                }
            } else if (depth == 3) {
                if (operation != null || !OPERATION_NS.equals(uri)) {
                    throw new Abort("Expected exactly one operation in " + OPERATION_NS);
                }
                operation = localName;
            } else if (depth == 4) {
                startArgument(localName, attributes);
            } else {
                startNestedValue(localName, attributes);
            }
        }

        private static void checkHeaderEntry(Attributes attributes) throws Abort {
            String mustUnderstand = attributes.getValue(SOAP_NS, "mustUnderstand");
            if (mustUnderstand == null || "0".equals(mustUnderstand) || "false".equals(mustUnderstand)) {
                return;
            }
            if (!"1".equals(mustUnderstand) && !"true".equals(mustUnderstand)) {
                throw new Abort("Illegal value of SOAP mustUnderstand attribute");
            }
            String actor = attributes.getValue(SOAP_NS, "actor");
            if (actor == null || SOAP_NEXT_ACTOR.equals(actor)) {
                throw new Abort(new SOAPRPCDecodingException("SOAP must understand error", true));
            }
        }

        private void startEnvelopeChild(String uri, String localName) throws Abort {
            if (SOAP_NS.equals(uri) && "Header".equals(localName) && !seenHeader && !seenBody) {
                seenHeader = true;
                inHeader = true;
            } else if (SOAP_NS.equals(uri) && "Body".equals(localName) && !seenBody) {
                seenBody = true;
            } else {
                throw new Abort("Expected one SOAP Body after an optional SOAP Header");
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) throws SAXException {
            if (!inHeader && depth >= 4) {
                finishValue();
            } else if (depth == 2) {
                inHeader = false;
            }
            depth--;
            namespaces.popContext();
        }

        @Override
        public void characters(char[] characters, int start, int length) throws SAXException {
            Value active = values.peek();
            if (active != null && active.text != null) {
                active.text.append(characters, start, length);
            } else if (!inHeader && !StringUtils.containsOnly(new String(characters, start, length), XML_SPACE)) {
                if (active != null) {
                    throw invalidArgument("Unexpected character data inside a collection");
                }
                throw new Abort("Unexpected character data outside a scalar argument");
            }
        }

        @Override
        public void error(SAXParseException error) throws SAXException {
            throw error;
        }

        private SOAPRPCRequest toRequest() throws SOAPRPCDecodingException {
            if (!seenBody || operation == null) {
                throw new SOAPRPCDecodingException("Expected one SOAP Body with one operation");
            }
            return new SOAPRPCRequest(operation, arguments);
        }

        private void startArgument(String localName, Attributes attributes) throws Abort {
            Matcher name = PARAMETER_NAME.matcher(localName);
            if (!name.matches()) {
                throw new Abort("Invalid parameter position");
            }
            try {
                position = Integer.parseInt(name.group(1));
            } catch (NumberFormatException e) {
                throw new Abort("Invalid parameter position");
            }
            if (arguments.containsKey(position)) {
                throw invalidArgument("Duplicate parameter");
            }
            Kind kind = readKind(attributes);
            requireValueKind(kind);
            values.push(new Value(localName, kind));
        }

        private Kind readKind(Attributes attributes) throws Abort {
            if (attributes.getValue("", "href") != null) {
                throw invalidArgument("href is not supported");
            }
            if (attributes.getValue(XSI_NS, "nil") != null) {
                throw invalidArgument("xsi:nil is not supported");
            }
            String type = attributes.getValue(XSI_NS, "type");
            if (type == null) {
                throw invalidArgument("Missing xsi:type");
            }
            type = StringUtils.strip(type, XML_SPACE);
            int colon = type.indexOf(':');
            if (colon == 0) {
                throw invalidArgument("Unsupported xsi:type");
            }
            String prefix = colon < 0 ? "" : type.substring(0, colon);
            String namespace = namespaces.getURI(prefix);
            String wireName = type.substring(colon + 1);
            for (Kind kind : Kind.values()) {
                if (kind.namespace.equals(namespace) && kind.wireName.equals(wireName)) {
                    return kind;
                }
            }
            throw invalidArgument("Unsupported xsi:type");
        }

        private void requireValueKind(Kind kind) throws Abort {
            if (kind == Kind.ENTRY) {
                throw invalidArgument("Unsupported xsi:type");
            }
        }

        private void requireString(Kind kind) throws Abort {
            if (kind != Kind.STRING) {
                throw invalidArgument("Expected xsd:string");
            }
        }

        private void startNestedValue(String localName, Attributes attributes) throws Abort {
            Value parent = values.peek();
            if (parent.text != null) {
                throw invalidArgument("Scalar argument contains a child element");
            }
            Kind kind = readKind(attributes);
            switch (parent.kind) {
                case SET:
                case LIST:
                    if (!"item".equals(localName)) {
                        throw invalidArgument("Expected an item element");
                    }
                    requireString(kind);
                    break;
                case MAP:
                    if (!"item".equals(localName) || kind != Kind.ENTRY) {
                        throw invalidArgument("Expected a map entry item");
                    }
                    break;
                case ENTRY:
                    if ("key".equals(localName) && parent.key == null) {
                        requireString(kind);
                    } else if ("value".equals(localName) && parent.value == null) {
                        requireValueKind(kind);
                    } else {
                        throw invalidArgument("Unexpected element in a map entry");
                    }
                    break;
                default:
                    throw new IllegalStateException("Scalar value cannot have children");
            }
            values.push(new Value(localName, kind));
        }

        private void finishValue() throws Abort {
            Value complete = values.pop();
            Value parent = values.peek();
            if (parent == null) {
                arguments.put(position, decodeValue(complete));
                return;
            }

            switch (parent.kind) {
                case SET:
                case LIST:
                    parent.items.add(complete.text.toString());
                    break;
                case MAP:
                    if (complete.key == null) {
                        throw invalidArgument("Map entry without a key");
                    }
                    parent.entries.put(complete.key, complete.value);
                    break;
                case ENTRY:
                    if ("key".equals(complete.name)) {
                        parent.key = complete.text.toString();
                    } else {
                        parent.value = decodeValue(complete);
                    }
                    break;
                default:
                    throw new IllegalStateException("Scalar value cannot have children");
            }
        }

        private Object decodeValue(Value value) throws Abort {
            switch (value.kind) {
                case STRING:
                    return value.text.toString();
                case INT:
                    return decodeInt(StringUtils.strip(value.text.toString(), XML_SPACE));
                case BOOLEAN:
                    switch (StringUtils.strip(value.text.toString(), XML_SPACE)) {
                        case "true":
                        case "1":
                            return Boolean.TRUE;
                        case "false":
                        case "0":
                            return Boolean.FALSE;
                        default:
                            throw invalidArgument("Invalid xsd:boolean value");
                    }
                case SET:
                case LIST:
                    return value.items;
                case MAP:
                    return value.entries;
                default:
                    throw new IllegalStateException("Map entry must be added to a map");
            }
        }

        private Integer decodeInt(String value) throws Abort {
            if (INTEGER.matcher(value).matches()) {
                try {
                    return Integer.valueOf(value);
                } catch (NumberFormatException ignored) {
                    // A lexical integer can still exceed the int range.
                }
            }
            throw invalidArgument("Invalid xsd:int value");
        }

        private Abort invalidArgument(String problem) {
            return new Abort(problem + " (parameter " + position + ")");
        }
    }
}
