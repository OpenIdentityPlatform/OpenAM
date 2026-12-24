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

import { readFile } from "node:fs/promises";
import { request as httpRequest } from "node:http";
import { request as httpsRequest } from "node:https";
import { json as readJson } from "node:stream/consumers";
import { expect, test } from "@playwright/test";
import { OPENAM_BASE, getAdminToken } from "../common/openam-commons.mjs";

const FIXTURES = new URL(
  "../../openam-core/src/test/resources/com/sun/identity/jaxrpc/golden/SMSObjectIF/",
  import.meta.url,
);
const SMS_ENDPOINT = "/jaxrpc/SMSObjectIF";

function readFixture(name, encoding) {
  return readFile(new URL(name, FIXTURES), encoding);
}

function postSoap(request, path, data) {
  return request.post(`${OPENAM_BASE}${path}`, {
    data,
    headers: {
      "Content-Type": 'text/xml; charset="utf-8"',
      SOAPAction: '""',
    },
    maxRedirects: 0,
  });
}

// Playwright includes request headers in failed API steps. Send login directly to OpenAM.
function postAuthentication(url, { headers }, ignoreHTTPSErrors) {
  const endpoint = new URL(url);
  const send = endpoint.protocol === "https:" ? httpsRequest : httpRequest;
  return new Promise((resolve, reject) => {
    const request = send(endpoint, {
      method: "POST",
      headers,
      rejectUnauthorized: !ignoreHTTPSErrors,
      signal: AbortSignal.timeout(30_000),
    }, (response) => resolve({ json: () => readJson(response) }));
    request.once("error", reject);
    request.end();
  });
}

function configuredRootSuffix() {
  const rootSuffix = process.env.OPENAM_ROOT_SUFFIX;
  if (!rootSuffix?.trim()) {
    throw new Error("OPENAM_ROOT_SUFFIX must contain the configuration store root DN");
  }
  return rootSuffix;
}

function escapeXmlText(value) {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}

async function parseXml(page, response) {
  return page.evaluateHandle((xml) => {
    const document = new DOMParser().parseFromString(xml, "application/xml");
    if (document.querySelector("parsererror")) {
      throw new Error("Response is not well-formed XML");
    }
    return document;
  }, await response.text());
}

async function soapResult(page, response, responseName) {
  const xml = await parseXml(page, response);
  return xml.evaluate((document, name) => {
    const namespaces = {
      soap: "http://schemas.xmlsoap.org/soap/envelope/",
      sms: "http://isp.com/wsdl",
    };
    const result = document.evaluate(
      `/soap:Envelope/soap:Body/sms:${name}/result`,
      document,
      (prefix) => namespaces[prefix] ?? null,
      XPathResult.FIRST_ORDERED_NODE_TYPE,
      null,
    ).singleNodeValue;
    // The legacy SOAP client looks up this attribute by its literal qualified name.
    const type = result?.getAttributeNode("xsi:type");
    const typeName = type?.namespaceURI === "http://www.w3.org/2001/XMLSchema-instance" ? type.value : null;
    const prefixSeparator = typeName?.indexOf(":") ?? -1;
    return result && {
      type: typeName,
      typeNamespaceURI: prefixSeparator > 0 ? result.lookupNamespaceURI(typeName.slice(0, prefixSeparator)) : null,
      text: result.textContent,
    };
  }, responseName);
}

const soapRpcRoutes = [
  SMS_ENDPOINT,
  "/jaxrpc/DirectoryManagerIF",
  "/jaxrpc/EntityObjectIF",
  "/jaxrpc/LibertyManagerIF",
  "/AssertionManagerServlet/AssertionManagerIF",
  "/FSAssertionManagerServlet/FSAssertionManagerIF",
  "/SecurityTokenManagerServlet/SecurityTokenManagerIF",
];

for (const route of soapRpcRoutes) {
  test(`${route} reports its status without publishing WSDL`, async ({ request }) => {
    const url = `${OPENAM_BASE}${route}`;
    const name = route.slice(route.lastIndexOf("/") + 1);
    const status = await request.get(url, { maxRedirects: 0 });

    expect(status.status()).toBe(200);
    expect(status.headers()["content-type"]?.split(";")[0].trim().toLowerCase()).toBe("text/html");
    expect(await status.body()).toEqual(Buffer.from(`<html><body>${name}: ACTIVE</body></html>`));

    const wsdl = await request.get(`${url}?WSDL`, { maxRedirects: 0 });
    expect(wsdl.status()).toBe(404);
  });
}

test("SMSObjectIF.checkForLocal matches the recorded response", async ({ request }) => {
  const payload = await readFixture("checkForLocal__ok.request.xml");
  const response = await postSoap(request, SMS_ENDPOINT, payload);

  expect(response.status()).toBe(200);
  expect(response.headers()["content-type"]?.split(";")[0].trim().toLowerCase()).toBe("text/xml");
  expect(await response.body()).toEqual(await readFixture("checkForLocal__ok.response.xml"));
});

test("SMSObjectIF.getRootSuffix returns the configured root DN", async ({ request, page }) => {
  const rootSuffix = configuredRootSuffix();
  const payload = await readFixture("getRootSuffix__ok.request.xml");
  const response = await postSoap(request, SMS_ENDPOINT, payload);

  expect(response.status()).toBe(200);
  expect(await soapResult(page, response, "getRootSuffixResponse")).toEqual({
    type: "xsd:string",
    typeNamespaceURI: "http://www.w3.org/2001/XMLSchema",
    text: rootSuffix,
  });
});

// Playwright traces include the SOAP payload containing the administrator token.
const testWithoutTrace = test.extend({ trace: "off" });

testWithoutTrace("SMSObjectIF.read returns a hashMap for the services entry", async ({ request, page, ignoreHTTPSErrors }) => {
  const rootSuffix = configuredRootSuffix();
  const authRequest = {
    post: (url, options) => postAuthentication(url, options, ignoreHTTPSErrors),
  };
  const token = await getAdminToken(authRequest).catch(() => {
    throw new Error("Administrator authentication request failed");
  });
  expect(typeof token === "string" && token.length > 0,
    "Administrator authentication must return an SSO token").toBe(true);

  const template = await readFixture("read__ok.request.xml", "utf8");
  const payload = template
    .replace(/(<String_1\b[^>]*>)arg1(<\/String_1>)/, (_, opening, closing) =>
      opening + escapeXmlText(token) + closing)
    .replace(/(<String_2\b[^>]*>)arg2(<\/String_2>)/, (_, opening, closing) =>
      opening + escapeXmlText(`ou=services,${rootSuffix}`) + closing);
  const response = await postSoap(request, SMS_ENDPOINT, payload).catch(() => {
    throw new Error("Authenticated SMSObjectIF.read request failed");
  });

  expect(response.status()).toBe(200);
  const result = await soapResult(page, response, "readResponse");
  expect(result?.type === "ns1:hashMap", "Expected an ns1:hashMap in readResponse").toBe(true);
  expect(result?.typeNamespaceURI === "http://java.sun.com/jax-rpc-ri/internal",
    "Expected the JAX-RPC RI type namespace in readResponse").toBe(true);
});

test("AssertionManagerServlet rejects an untrusted caller", async ({ request }) => {
  // This test's API request context starts without a session or client certificate.
  const payload = await readFixture("checkForLocal__ok.request.xml");
  const response = await postSoap(request, "/AssertionManagerServlet/AssertionManagerIF", payload);

  expect(response.status()).toBe(403);
});

async function fixtureElement(page, filename) {
  const xml = await readFile(new URL(`./identityservices/${filename}.xml`, import.meta.url), "utf8");
  return page.evaluate((text) => {
    const document = new DOMParser().parseFromString(text, "application/xml");
    const bodies = document.getElementsByTagNameNS("http://schemas.xmlsoap.org/soap/envelope/", "Body");
    if (bodies.length !== 1 || bodies[0].childElementCount !== 1) {
      throw new Error("Expected one SOAP body element in the IdentityServices fixture");
    }
    const element = bodies[0].firstElementChild;
    return { namespace: element.namespaceURI, name: element.localName };
  }, xml);
}

test("IdentityServices publishes a document/literal WSDL", async ({ request, page }) => {
  const endpoint = `${OPENAM_BASE}/identityservices/IdentityServices`;
  const response = await request.get(`${endpoint}?wsdl`, {
    maxRedirects: 0,
  });

  expect(response.status()).toBe(200);
  const xml = await parseXml(page, response);
  const wsdl = await xml.evaluate((document) => {
    const wsdlNamespace = "http://schemas.xmlsoap.org/wsdl/";
    const soapNamespace = "http://schemas.xmlsoap.org/wsdl/soap/";
    const root = document.documentElement;

    function childrenNamed(parent, namespace, name) {
      return Array.from(parent.children).filter(
        (child) => child.namespaceURI === namespace && child.localName === name,
      );
    }

    function bodyUses(operation, direction) {
      return childrenNamed(operation, wsdlNamespace, direction).map((message) =>
        childrenNamed(message, soapNamespace, "body").map((body) => body.getAttribute("use")),
      );
    }

    function reference(element, attribute) {
      const parts = (element.getAttribute(attribute) ?? "").split(":");
      if (parts.length > 2 || parts.includes("")) throw new Error(`Invalid WSDL ${attribute} reference`);
      const name = parts.pop();
      return { namespace: element.lookupNamespaceURI(parts[0] ?? null), name };
    }

    function messageElement(operation, direction) {
      const label = operation.getAttribute("name") + " " + direction;
      const links = childrenNamed(operation, wsdlNamespace, direction);
      if (links.length !== 1) throw new Error(`Expected one ${label} message reference`);
      const { namespace, name } = reference(links[0], "message");
      const messages = childrenNamed(root, wsdlNamespace, "message").filter(
        (message) => message.getAttribute("name") === name,
      );
      if (namespace !== root.getAttribute("targetNamespace") || messages.length !== 1) {
        throw new Error(`Cannot resolve ${label} message ${name}`);
      }
      const parts = childrenNamed(messages[0], wsdlNamespace, "part");
      if (parts.length !== 1) throw new Error(`Expected one part in ${label} message ${name}`);
      return reference(parts[0], "element");
    }

    const services = childrenNamed(root, wsdlNamespace, "service").map((service) => ({
      name: service.getAttribute("name"),
      ports: childrenNamed(service, wsdlNamespace, "port").map((port) => ({
        name: port.getAttribute("name"),
        binding: reference(port, "binding"),
        addresses: childrenNamed(port, soapNamespace, "address").map((address) => address.getAttribute("location")),
      })),
    }));
    const portTypes = childrenNamed(root, wsdlNamespace, "portType").map((type) => ({
      name: type.getAttribute("name"),
      operations: childrenNamed(type, wsdlNamespace, "operation").map((op) => ({
        name: op.getAttribute("name"),
        input: messageElement(op, "input"),
        output: messageElement(op, "output"),
      })).sort((a, b) => a.name.localeCompare(b.name)),
    }));
    const bindings = childrenNamed(root, wsdlNamespace, "binding").flatMap((binding) =>
      childrenNamed(binding, soapNamespace, "binding").map((soapBinding) => {
        const style = soapBinding.getAttribute("style") ?? "document";
        return {
          name: binding.getAttribute("name"),
          type: reference(binding, "type"),
          style,
          operations: childrenNamed(binding, wsdlNamespace, "operation").map((operation) => ({
            name: operation.getAttribute("name"),
            style: childrenNamed(operation, soapNamespace, "operation")[0]?.getAttribute("style") ?? style,
            input: bodyUses(operation, "input"),
            output: bodyUses(operation, "output"),
          })),
        };
      }),
    );
    return {
      name: root.getAttribute("name"),
      namespace: root.getAttribute("targetNamespace"),
      isDefinitions: root.namespaceURI === wsdlNamespace && root.localName === "definitions",
      services,
      portTypes,
      bindings,
    };
  });

  const namespace = "http://opensso.idsvcs.identity.sun.com/";
  const operations = ["attributes", "getCookieNameForToken", "getCookieNamesToForward", "log", "read"];
  expect(wsdl).toMatchObject({ isDefinitions: true, name: "IdentityServices", namespace });
  expect(wsdl.services).toEqual([{
    name: "IdentityServicesImplService",
    ports: [{
      name: "IdentityServicesImplPort",
      binding: { namespace, name: "IdentityServicesImplPortBinding" },
      addresses: [endpoint],
    }],
  }]);
  const expectedOperations = await Promise.all(operations.map(async (name) => ({
    name,
    input: await fixtureElement(page, name + ".request"),
    output: await fixtureElement(page, name + ".response"),
  })));
  expect(wsdl.portTypes).toEqual([{ name: "IdentityServicesImpl", operations: expectedOperations }]);
  expect(wsdl.bindings).toHaveLength(1);
  const [binding] = wsdl.bindings;
  expect(binding.name).toBe("IdentityServicesImplPortBinding");
  expect(binding.type).toEqual({ namespace, name: "IdentityServicesImpl" });
  expect(binding.style).toBe("document");
  expect(binding.operations.map(({ name }) => name).sort()).toEqual(operations);
  for (const { name, style, input, output } of binding.operations) {
    expect(style, `${name} SOAP operation style`).toBe("document");
    expect(input, `${name} input SOAP body`).toEqual([["literal"]]);
    expect(output, `${name} output SOAP body`).toEqual([["literal"]]);
  }
});
