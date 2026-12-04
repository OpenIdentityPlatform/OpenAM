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

import static org.assertj.core.api.Assertions.assertThat;
import static org.testng.Assert.expectThrows;

import com.sun.identity.shared.xml.XMLUtils;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.xml.sax.XMLReader;

@Test
public class SOAPRPCRequestReaderTest {

    private static final String SOAP_NS = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String RI_NS = "http://java.sun.com/jax-rpc-ri/internal";
    private static final String OPERATION = "<m:read/>";

    public void decodesArgumentlessClientRequest() throws Exception {
        String xml = new SOAPClient().encodeMessage("checkForLocal", new Object[0]);
        SOAPRPCRequest request = decode(xml);
        assertThat(request.getOperation()).isEqualTo("checkForLocal");
        assertThat(request.getPositions()).isEmpty();
    }

    public void acceptsHeaderAtDepth32AndIgnoresItsElements() throws Exception {
        assertThat(decode(envelope(headerAtDepth(32) + body(OPERATION))).getOperation())
            .isEqualTo("read");
    }

    public void rejectsHeaderAtDepth33() {
        assertThat(rejected(envelope(headerAtDepth(33) + body(OPERATION))))
            .hasMessageContaining("Element depth exceeds 32");
    }

    @DataProvider
    private static Object[][] invalidEnvelopes() {
        return new Object[][] {
            {"SOAP 1.2", envelope(body(OPERATION)).replace(SOAP_NS,
                "http://www.w3.org/2003/05/soap-envelope")},
            {"missing Body", envelope("<s:Header/>")},
            {"duplicate Body", envelope(body(OPERATION) + body(""))},
            {"empty Body", envelope(body(""))},
            {"extra operation", envelope(body(OPERATION + "<m:second/>"))},
            {"foreign operation", envelope(body("<read xmlns=\"urn:foreign\"/>"))}
        };
    }

    @Test(dataProvider = "invalidEnvelopes")
    public void rejectsInvalidEnvelope(String invalidShape, String xml) {
        assertThat(rejected(xml).getMessage()).as(invalidShape).isNotEmpty();
    }

    public void rejectsRepeatedOrMisplacedHeader() {
        rejected(envelope("<s:Header/><s:Header/>" + body(OPERATION)));
        rejected(envelope(body(OPERATION) + "<s:Header/>"));
    }

    public void rejectsForeignEnvelopeChildrenAndStrayText() {
        rejected(envelope("<m:Header/>" + body(OPERATION)));
        rejected(envelope("stray" + body(OPERATION)));
        rejected(envelope(body("stray" + OPERATION)));
        rejected(envelope(body("<m:read>stray</m:read>")));
    }

    public void rejectsBareDoctypeOnOtherwiseValidEnvelope() throws Exception {
        String xml = envelope(body(OPERATION));
        assertThat(decode(xml).getOperation()).isEqualTo("read");
        assertThat(rejected("<!DOCTYPE s:Envelope>" + xml)).hasMessage("Request cannot be parsed");
    }

    public void rejectsMalformedXmlWithSafeDiagnostics() {
        String xml = envelope(body(OPERATION)).replace("</s:Envelope>", "<m:privateMarker");
        SOAPRPCDecodingException error = rejected(xml);
        assertThat(error).hasMessage("Request cannot be parsed");
        assertThat(error.getCause()).isNull();
        assertThat(rejected(arguments("<Arg_3 i:type=\"xsd:int\">7</Wrong>")))
            .hasMessage("Request cannot be parsed (parameter 3)");
    }

    public void leavesSharedParserConfigurationUntouched() throws Exception {
        String feature = "http://apache.org/xml/features/disallow-doctype-decl";
        XMLReader shared = XMLUtils.getSafeSAXParser(false).getXMLReader();
        boolean original = shared.getFeature(feature);
        try {
            shared.setFeature(feature, false);
            decode(envelope(body(OPERATION)));
            assertThat(shared.getFeature(feature)).isFalse();
        } finally {
            shared.setFeature(feature, original);
        }
    }

    public void decodesSparseClientScalarsAndPreservesEscapedText() throws Exception {
        String text = " <a&b> \"q\" 'a' / é\n ";
        SOAPRPCRequest request = decode(new SOAPClient().encodeMessage(
            "modify", new Object[] {text, null, 7, true}));
        assertThat(request.getPositions()).containsExactly(1, 3, 4);
        assertThat(request.getArgument(1)).isEqualTo(text);
        assertThat(request.getArgument(2)).isNull();
        assertThat(request.getArgument(3)).isEqualTo(Integer.valueOf(7));
        assertThat(request.getArgument(4)).isEqualTo(Boolean.TRUE);
    }

    public void resolvesTypeAliasesAndDefaultNamespaceInElementScope() throws Exception {
        String schema = XMLConstants.W3C_XML_SCHEMA_NS_URI;
        SOAPRPCRequest request = decode(arguments(
            "<Arg_1 xmlns:xsd=\"urn:foreign\" xmlns:t=\"" + schema + "\" i:type=\"t:boolean\">1</Arg_1>"
            + parameter("Arg_2", "xsd:int", "2")
            + "<Arg_3 xmlns=\"" + schema + "\" i:type=\"string\">three</Arg_3>"));
        assertThat(request.getArgument(1)).isEqualTo(Boolean.TRUE);
        assertThat(request.getArgument(2)).isEqualTo(Integer.valueOf(2));
        assertThat(request.getArgument(3)).isEqualTo("three");
    }

    public void decodesIntegerBoundariesBooleanFormsAndEmptyString() throws Exception {
        SOAPRPCRequest request = decode(arguments(
            parameter("Arg_1", "xsd:int", "\t-2147483648\n")
            + parameter("Arg_2", "xsd:int", " +2147483647 ")
            + parameter("Arg_3", "xsd:boolean", "\tfalse ")
            + parameter("Arg_4", "xsd:boolean", " 0\n")
            + parameter("Arg_5", "xsd:string", "")));
        assertThat(request.getArgument(1)).isEqualTo(Integer.valueOf(Integer.MIN_VALUE));
        assertThat(request.getArgument(2)).isEqualTo(Integer.valueOf(Integer.MAX_VALUE));
        assertThat(request.getArgument(3)).isEqualTo(Boolean.FALSE);
        assertThat(request.getArgument(4)).isEqualTo(Boolean.FALSE);
        assertThat(request.getArgument(5)).isEqualTo("");
    }

    public void rejectsMissingOrForeignSchemaInstanceTypeAttribute() {
        assertThat(rejected(arguments("<Arg_1/>"))).hasMessageContaining("Missing xsi:type");
        assertThat(rejected(arguments("<Arg_1 m:type=\"xsd:string\"/>")))
            .hasMessageContaining("Missing xsi:type");
    }

    public void rejectsUnsupportedMalformedAndOutOfScopeTypeNames() {
        String[] unsupported = {
            "<Arg_1 xmlns:xsd=\"urn:foreign\" i:type=\"xsd:string\"/>",
            "<Arg_1 xmlns=\"" + XMLConstants.W3C_XML_SCHEMA_NS_URI + "\" i:type=\":string\"/>",
            "<Arg_1 xmlns:r=\"urn:foreign\" i:type=\"r:hashSet\"/>",
            parameter("Arg_1", "r:mapEntry", ""),
            parameter("Arg_1", "xsd:long", "<m:extra/>"),
            "<Arg_1 xmlns:t=\"" + XMLConstants.W3C_XML_SCHEMA_NS_URI + "\" i:type=\"t:string\"/>"
                + parameter("Arg_2", "t:string", "out of scope")
        };
        for (int index = 0; index < unsupported.length; index++) {
            int position = index == unsupported.length - 1 ? 2 : 1;
            assertThat(rejected(arguments(unsupported[index])))
                .hasMessage("Unsupported xsi:type (parameter " + position + ")");
        }
    }

    public void rejectsDuplicatePositionsEvenWithDifferentElementNames() {
        assertThat(rejected(arguments(parameter("First_1", "xsd:string", "a")
            + parameter("Second_1", "xsd:int", "2")))).hasMessage("Duplicate parameter (parameter 1)");
    }

    public void rejectsNoncanonicalAndOverflowingPositions() {
        for (String name : new String[] {"Arg_0", "Arg_01", "Arg_2147483648", "Arg", "Wrong-Name_1"}) {
            assertThat(rejected(arguments(parameter(name, "xsd:string", ""))))
                .hasMessageContaining("Invalid parameter position");
        }
    }

    public void rejectsHrefEvenWithTypeAndInlineText() {
        assertThat(rejected(arguments("<Arg_1 i:type=\"xsd:string\" href=\"#id\">a</Arg_1>")))
            .hasMessageContaining("href is not supported");
    }

    public void rejectsNilAttributeEvenWithType() {
        for (String value : new String[] {"1", "true", "false"}) {
            assertThat(rejected(arguments("<Arg_1 i:type=\"xsd:string\" i:nil=\"" + value + "\"/>")))
                .hasMessageContaining("xsi:nil is not supported");
        }
    }

    public void rejectsMalformedIntegersWithoutRetainingArgumentText() {
        String[] invalid = {"privateMarker42", "2147483648", "-2147483649", "\u0661", "7&#x1F;"};
        for (String value : invalid) {
            String xml = "<?xml version=\"1.1\"?>" + arguments(parameter("Arg_3", "xsd:int", value));
            SOAPRPCDecodingException error = rejected(xml);
            assertThat(error).hasMessage("Invalid xsd:int value (parameter 3)");
            assertThat(error.getCause()).isNull();
        }
    }

    public void rejectsMalformedBooleanInsteadOfCoercingToFalse() {
        for (String value : new String[] {"TRUE", "2", ""}) {
            assertThat(rejected(arguments(parameter("Arg_1", "xsd:boolean", value))))
                .hasMessage("Invalid xsd:boolean value (parameter 1)");
        }
    }

    public void rejectsNestedElementsInScalarValues() {
        assertThat(rejected(arguments(parameter("Arg_1", "xsd:string", "a<m:extra/>b"))))
            .hasMessage("Scalar argument contains a child element (parameter 1)");
    }

    public void decodesOutOfOrderPositionsWithoutAllocatingMissingSlots() throws Exception {
        SOAPRPCRequest request = decode(arguments(parameter("Arg_2147483647", "xsd:int", "2")
            + parameter("Arg_1", "xsd:string", "first")));
        assertThat(request.getPositions()).containsExactly(1, Integer.MAX_VALUE);
        assertThat(request.getArgument(Integer.MAX_VALUE)).isEqualTo(Integer.valueOf(2));
        assertThat(request.getArgument(2)).isNull();
    }

    public void snapshotsArgumentsAndExposesReadOnlyPositions() {
        Map<Integer, Object> arguments = new HashMap<>();
        arguments.put(3, "original");
        SOAPRPCRequest request = new SOAPRPCRequest("read", arguments);
        arguments.clear();
        assertThat(request.getPositions()).containsExactly(3);
        assertThat(request.getArgument(3)).isEqualTo("original");
        expectThrows(UnsupportedOperationException.class, () -> request.getPositions().remove(3));
    }

    public void decodesClientCollectionsWithExactTypes() throws Exception {
        Set<?> set = Set.of(7, " <&> ");
        List<String> list = List.of("second", "", "first", "second");
        Map<?, ?> map = Map.of(42, " value ", "set", set, "list", list,
            "map", Map.of("inner", set));

        SOAPRPCRequest request = decode(new SOAPClient().encodeMessage(
            "create", new Object[] {set, null, list, map, true}));

        assertThat(request.getOperation()).isEqualTo("create");
        assertThat(request.getPositions()).containsExactly(1, 3, 4, 5);
        assertThat(request.getArgument(1)).isExactlyInstanceOf(HashSet.class)
            .isEqualTo(Set.of("7", " <&> "));
        assertThat(request.getArgument(3)).isExactlyInstanceOf(LinkedList.class).isEqualTo(list);
        assertThat(request.getArgument(4)).isExactlyInstanceOf(HashMap.class);
        Map<?, ?> decoded = (Map<?, ?>) request.getArgument(4);
        assertThat(decoded).hasSize(4);
        assertThat(decoded.get("42")).isEqualTo(" value ");
        assertThat(decoded.get("set")).isExactlyInstanceOf(HashSet.class)
            .isEqualTo(Set.of("7", " <&> "));
        assertThat(decoded.get("list")).isExactlyInstanceOf(LinkedList.class).isEqualTo(list);
        assertThat(decoded.get("map")).isExactlyInstanceOf(HashMap.class);
        assertThat(((Map<?, ?>) decoded.get("map")).get("inner"))
            .isExactlyInstanceOf(HashSet.class).isEqualTo(Set.of("7", " <&> "));
        assertThat(request.getArgument(5)).isEqualTo(Boolean.TRUE);
    }

    public void decodesEmptyCollectionsAndDistinguishesOmittedMapValues() throws Exception {
        String present = parameter("item", "r:mapEntry", parameter("key", "xsd:string", "empty")
            + parameter("value", "xsd:string", ""));
        String overwritten = parameter("item", "r:mapEntry",
            parameter("key", "xsd:string", "omitted") + parameter("value", "xsd:string", "old"));
        String omitted = parameter("item", "r:mapEntry", parameter("key", "xsd:string", "omitted"));
        SOAPRPCRequest request = decode(arguments(parameter("Arg_1", "r:hashSet", "")
            + parameter("Arg_2", "r:linkedList", "") + parameter("Arg_3", "r:hashMap", "")
            + parameter("Arg_4", "r:hashMap", present + overwritten + omitted)));

        assertThat(request.getArgument(1)).isExactlyInstanceOf(HashSet.class).isEqualTo(Set.of());
        assertThat(request.getArgument(2)).isExactlyInstanceOf(LinkedList.class).isEqualTo(List.of());
        assertThat(request.getArgument(3)).isExactlyInstanceOf(HashMap.class).isEqualTo(Map.of());
        Map<String, Object> expected = new HashMap<>();
        expected.put("empty", "");
        expected.put("omitted", null);
        assertThat(request.getArgument(4)).isExactlyInstanceOf(HashMap.class).isEqualTo(expected);
    }

    public void resolvesCollectionTypesInElementNamespaceScope() throws Exception {
        String key = "<key xmlns:t=\"" + XMLConstants.W3C_XML_SCHEMA_NS_URI
            + "\" i:type=\"t:string\">list</key>";
        String item = parameter("item", "t:mapEntry", key
            + parameter("value", "t:linkedList", parameter("item", "xsd:string", "ok")));
        Object decoded = decode(arguments("<Arg_1 xmlns:t=\"" + RI_NS
            + "\" i:type=\"t:hashMap\">" + item + "</Arg_1>")).getArgument(1);

        assertThat(decoded).isExactlyInstanceOf(HashMap.class);
        assertThat(((Map<?, ?>) decoded).get("list")).isExactlyInstanceOf(LinkedList.class)
            .isEqualTo(List.of("ok"));
    }

    public void appliesSetAndListSemanticsToRepeatedItems() throws Exception {
        String items = parameter("item", "xsd:string", "second")
            + parameter("item", "xsd:string", "first") + parameter("item", "xsd:string", "second");
        SOAPRPCRequest request = decode(arguments(parameter("Arg_1", "r:hashSet", items)
            + parameter("Arg_2", "r:linkedList", items)));

        assertThat(request.getArgument(1)).isEqualTo(Set.of("first", "second"));
        assertThat(request.getArgument(2)).isEqualTo(List.of("second", "first", "second"));
    }

    public void ignoresSoapEncodingArrayTypeWhenDecodingListItems() throws Exception {
        String items = parameter("item", "xsd:string", "second")
            + parameter("item", "xsd:string", "first");
        Object decoded = decode(arguments("<Arg_1 xmlns:enc=\"http://schemas.xmlsoap.org/soap/encoding/\""
            + " i:type=\"r:linkedList\" enc:arrayType=\"xsd:int[0]\">" + items + "</Arg_1>")).getArgument(1);

        assertThat(decoded).isExactlyInstanceOf(LinkedList.class).isEqualTo(List.of("second", "first"));
    }

    public void rejectsNonStringItemsAndMapKeys() {
        for (String type : List.of("r:hashSet", "r:linkedList")) {
            assertThat(rejected(arguments(parameter("Arg_1", type,
                parameter("item", "xsd:int", "7"))))).hasMessage("Expected xsd:string (parameter 1)");
        }
        String entry = parameter("item", "r:mapEntry", parameter("key", "xsd:boolean", "true"));
        assertThat(rejected(arguments(parameter("Arg_2", "r:hashMap", entry))))
            .hasMessage("Expected xsd:string (parameter 2)");
    }

    public void rejectsInvalidCollectionStructure() {
        String key = parameter("key", "xsd:string", "k");
        String value = parameter("value", "xsd:string", "v");
        String[][] cases = {
            {parameter("Arg_1", "r:hashSet", parameter("other", "xsd:string", "x")),
                "Expected an item element"},
            {parameter("Arg_1", "r:hashMap", parameter("item", "xsd:string", "x")),
                "Expected a map entry item"},
            {parameter("Arg_1", "r:hashMap", parameter("item", "r:mapEntry", value)),
                "Map entry without a key"},
            {parameter("Arg_1", "r:hashMap", parameter("item", "r:mapEntry", key + key)),
                "Unexpected element in a map entry"},
            {parameter("Arg_1", "r:hashMap", parameter("item", "r:mapEntry", key + value + value)),
                "Unexpected element in a map entry"},
            {parameter("Arg_1", "r:hashMap", parameter("item", "r:mapEntry",
                key + parameter("value", "r:mapEntry", key))), "Unsupported xsi:type"},
            {parameter("Arg_1", "r:linkedList", "privateMarker"),
                "Unexpected character data inside a collection"}
        };
        for (String[] testCase : cases) {
            assertThat(rejected(arguments(testCase[0]))).hasMessage(testCase[1] + " (parameter 1)");
        }
    }

    public void rejectsInvalidNestedValueAttributes() {
        String key = parameter("key", "xsd:string", "privateMarker");
        String[][] cases = {
            {"<value i:type=\"xsd:string\" href=\"#privateMarker\"/>", "href is not supported"},
            {"<value i:type=\"xsd:string\" i:nil=\"false\"/>", "xsi:nil is not supported"},
            {parameter("value", "xsd:long", "privateMarker"), "Unsupported xsi:type"}
        };
        for (String[] testCase : cases) {
            String entry = parameter("item", "r:mapEntry", key + testCase[0]);
            SOAPRPCDecodingException error = rejected(arguments(parameter("Arg_3", "r:hashMap", entry)));
            assertThat(error).hasMessage(testCase[1] + " (parameter 3)");
            assertThat(error.getCause()).isNull();
        }
    }

    public void decodesScalarMapValues() throws Exception {
        String integer = parameter("item", "r:mapEntry", parameter("key", "xsd:string", "number")
            + parameter("value", "xsd:int", " +7 "));
        String bool = parameter("item", "r:mapEntry", parameter("value", "xsd:boolean", "1")
            + parameter("key", "xsd:string", "flag"));

        assertThat(decode(arguments(parameter("Arg_1", "r:hashMap", integer + bool))).getArgument(1))
            .isEqualTo(Map.of("number", 7, "flag", true));
    }

    public void acceptsCollectionAtDepth32() throws Exception {
        Object decoded = decode(new SOAPClient().encodeMessage("create",
            new Object[] {fourteenNestedMaps(Set.of())})).getArgument(1);
        for (int level = 0; level < 14; level++) {
            assertThat(decoded).isExactlyInstanceOf(HashMap.class);
            decoded = ((Map<?, ?>) decoded).get("k");
        }
        assertThat(decoded).isExactlyInstanceOf(HashSet.class).isEqualTo(Set.of());
    }

    public void rejectsCollectionItemAtDepth33() throws Exception {
        String xml = new SOAPClient().encodeMessage("create",
            new Object[] {fourteenNestedMaps(Set.of("leaf"))});
        assertThat(rejected(xml)).hasMessage("Element depth exceeds 32");
    }

    private static Object fourteenNestedMaps(Object leaf) {
        // The argument starts at depth 4. Each map adds an item and its value.
        Object value = leaf;
        for (int level = 0; level < 14; level++) {
            value = Map.of("k", value);
        }
        return value;
    }

    private static String arguments(String contents) {
        return envelope(body("<m:read>" + contents + "</m:read>"));
    }

    private static String parameter(String name, String type, String text) {
        return "<" + name + " i:type=\"" + type + "\">" + text + "</" + name + ">";
    }

    private static String headerAtDepth(int depth) {
        return "<s:Header>" + "<m:ignored>".repeat(depth - 2)
            + "</m:ignored>".repeat(depth - 2) + "</s:Header>";
    }

    private static String envelope(String contents) {
        return "<s:Envelope xmlns:s=\"" + SOAP_NS + "\" xmlns:m=\"http://isp.com/wsdl\""
            + " xmlns:r=\"" + RI_NS + "\""
            + " xmlns:i=\"" + XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI + "\""
            + " xmlns:xsd=\"" + XMLConstants.W3C_XML_SCHEMA_NS_URI + "\">"
            + contents + "</s:Envelope>";
    }

    private static String body(String contents) {
        return "<s:Body>" + contents + "</s:Body>";
    }

    private static SOAPRPCRequest decode(String xml) throws SOAPRPCDecodingException {
        return SOAPRPCRequestReader.read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static SOAPRPCDecodingException rejected(String xml) {
        return expectThrows(SOAPRPCDecodingException.class, () -> decode(xml));
    }
}
