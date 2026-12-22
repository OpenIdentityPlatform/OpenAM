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

import { execFile } from "node:child_process";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { promisify } from "node:util";
import { expect, test as base } from "@playwright/test";
import { ADMIN_PASS, ADMIN_USER, OPENAM_BASE, getAuthToken } from "../common/openam-commons.mjs";

const endpoint = OPENAM_BASE + "/identityservices/IdentityServices";
const root = OPENAM_BASE + "/json/realms/root";
const users = root + "/users";
const userVersion = "resource=3.0,protocol=2.1";
const execFileAsync = promisify(execFile);
let ssoCookie;

async function readJson(response, label) {
  return response.json().catch(() => { throw new Error(`Invalid ${label} response`); });
}

async function rest(label, url, { method = "POST", token, version, headers, data, status = 200 } = {}) {
  const response = await fetch(url, {
    method,
    headers: {
      "Content-Type": "application/json",
      "Accept-API-Version": version ?? "resource=2.0,protocol=1.0",
      ...(token && { [ssoCookie]: token }),
      ...headers,
    },
    body: data && JSON.stringify(data),
    redirect: "manual",
    signal: AbortSignal.timeout(15_000),
  }).catch(() => { throw new Error(`${label} request failed`); });
  expect([status].flat(), label).toContain(response.status);
  return response;
}

async function login(username, password) {
  const token = await getAuthToken({
    post: (url, { headers }) => rest("Fixture login", url, { headers }),
  }, username, password).catch(() => { throw new Error("Fixture login failed"); });
  if (typeof token !== "string" || !token) throw new Error("Fixture login returned no session");
  return token;
}

async function logout(token) {
  await rest("Fixture logout", root + "/sessions?_action=logout", { token, version: "resource=1.2,protocol=1.0" });
  await rest("Closed session", users + "?_action=idFromSession", { token, status: 401 });
}

async function removeProfile(options, username, cn, unconfirmedCreate) {
  const url = users + "/" + username;
  const find = (status) => rest("Lookup fixture user", url, { ...options, method: "GET", status });
  let lookup;
  if (unconfirmedCreate) {
    // A gateway timeout can precede the write. A 404 cannot confirm absence in this case.
    await expect(async () => {
      lookup = await find(200);
    }).toPass({ timeout: 5_000 });
  } else {
    lookup = await find([200, 404]);
    if (lookup.status === 404) return;
  }
  const user = await readJson(lookup, "fixture user");
  if (user.realm !== "/" || user.username !== username || !Array.isArray(user.cn)
      || user.cn.length !== 1 || user.cn[0] !== cn) {
    throw new Error("Cannot verify fixture user ownership");
  }
  await rest("Delete fixture user", url, { ...options, method: "DELETE" });
  await rest("Confirm fixture user removal", url, { ...options, method: "GET", status: 404 });
}

// Separate fixture teardowns let Playwright attempt every cleanup even if an
// assertion, logout or user deletion fails.
const test = base.extend({
  admin: async ({}, use) => {
    const admin = await login(ADMIN_USER, ADMIN_PASS);
    await use(admin);
    await logout(admin);
  },
  profile: async ({ admin }, use) => {
    const username = "soap" + randomUUID().replaceAll("-", "");
    const cn = "owner-" + randomUUID();
    const givenName = "profile-" + randomUUID();
    const password = "Aa1!" + randomUUID();
    const options = { token: admin, version: userVersion };
    let created = false;
    let failure;
    try {
      await rest("Create fixture user", users + "?_action=create", {
        ...options, status: 201,
        data: { username, userpassword: password, cn, givenName, sn: "Test", mail: username + "@example.org" },
      });
      created = true;
      await use({ username, givenName, password });
    } catch (error) {
      failure = error;
    }
    try {
      await removeProfile(options, username, cn, !created);
    } catch (error) {
      const reason = failure ? failure.message + "\n" : "";
      throw new Error(`${reason}Could not verify cleanup of fixture user ${username}`, { cause: error });
    }
    if (failure) throw failure;
  },
});

// Both the request and the attributes response can carry a live session.
test.use({ trace: "off", screenshot: "off", video: "off" });

async function template(name, values) {
  let xml = await readFile(new URL(`./identityservices/${name}.xml`, import.meta.url), "utf8");
  if (values.lbCookie === "<absent>") xml = xml.replace("<return>{{lbCookie}}</return>", "");
  return xml.replace(/{{(\w+)}}/g, (_, key) => {
    const value = values[key];
    if (key === "lbCookie" && value === "") return "";
    if (!value) throw new Error(`Missing ${key} for ${name}`);
    return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
  });
}

// Compare expanded names, including QName-valued fault codes and types. Only
// return a path from the fixture, never response data or the substituted XML.
function compareSoap({ expected, actual }) {
  const xsi = "http://www.w3.org/2001/XMLSchema-instance";
  function parse(xml) {
    const document = new DOMParser().parseFromString(xml, "application/xml");
    if (document.querySelector("parsererror")) throw new Error("Malformed SOAP XML");
    return document.documentElement;
  }

  function qname(element, value) {
    if (value === null) return null;
    const parts = value.split(":");
    if (parts.length > 2 || parts.includes("")) throw new Error("Invalid SOAP QName");
    const name = parts.pop();
    return [element.lookupNamespaceURI(parts[0] ?? null), name].join("#");
  }

  function compare(want, got, path) {
    if (!got || got.namespaceURI !== want.namespaceURI || got.localName !== want.localName) return path;
    if (want.getAttributeNS(xsi, "nil") !== got.getAttributeNS(xsi, "nil")) return path + "/@nil";
    if (qname(want, want.getAttributeNS(xsi, "type")) !== qname(got, got.getAttributeNS(xsi, "type"))) {
      return path + "/@type";
    }
    if (want.childElementCount !== got.childElementCount) return path + " child count";
    if (!want.childElementCount) {
      const value = (node) => node.localName === "faultcode" ? qname(node, node.textContent) : node.textContent;
      return value(want) === value(got) ? null : path;
    }
    if (Array.from(got.childNodes).some((node) =>
      (node.nodeType === Node.TEXT_NODE || node.nodeType === Node.CDATA_SECTION_NODE) && node.textContent.trim())) {
      return path + " unexpected text";
    }
    for (const [index, child] of Array.from(want.children).entries()) {
      const mismatch = compare(child, got.children[index], path + "/" + child.localName);
      if (mismatch) return mismatch;
    }
    return null;
  }

  return compare(parse(expected), parse(actual), "Envelope");
}

async function checkSoap(page, operation, values, fault) {
  const payload = await template(operation + ".request", values);
  const expected = await template((fault ?? operation) + ".response", values);
  const label = fault ?? operation;
  // Keep authenticated HTTP exchanges out of Playwright API steps.
  const response = await fetch(endpoint, {
    method: "POST",
    headers: { "Content-Type": "text/xml; charset=utf-8", SOAPAction: '""' },
    body: payload,
    redirect: "manual",
    signal: AbortSignal.timeout(15_000),
  }).catch(() => { throw new Error(`IdentityServices ${label} request failed`); });

  expect(response.status, label).toBe(fault ? 500 : 200);
  expect(response.headers.get("content-type")?.split(";")[0], label).toBe("text/xml");
  const actual = await response.text();
  const mismatch = await page.evaluate(compareSoap, { expected, actual });
  expect(mismatch, `IdentityServices ${label} response mismatch`).toBeNull();
}

test.beforeAll(async ({ request }) => {
  const info = await request.get(OPENAM_BASE + "/json/serverinfo/*", {
    headers: { "Accept-API-Version": "protocol=1.0,resource=1.0" },
  });
  expect(info.status()).toBe(200);
  ssoCookie = (await info.json()).cookieName;
  expect(ssoCookie).toEqual(expect.any(String));
  expect(ssoCookie).not.toBe("");
});

test("IdentityServices returns the configured SSO and forwarding cookie names", async ({ page }) => {
  const lbCookie = process.env.OPENAM_LB_COOKIE_NAME ?? "amlbcookie";
  await checkSoap(page, "getCookieNameForToken", { ssoCookie });
  await checkSoap(page, "getCookieNamesToForward", { ssoCookie, lbCookie });
});

test("IdentityServices attributes and read return the profile and typed faults", async ({ page, admin, profile }) => {
  const { username, givenName, password } = profile;
  const subject = await login(username, password);
  try {
    await checkSoap(page, "attributes", { subject, givenName });
    await checkSoap(page, "read", { admin, username, givenName });
  } finally {
    await logout(subject);
  }
  await checkSoap(page, "attributes", { subject }, "TokenExpired");
  const missing = "missing" + randomUUID().replaceAll("-", "");
  await rest("Confirm absent identity", users + "/" + missing, {
    method: "GET", token: admin, version: userVersion, status: 404,
  });
  await checkSoap(page, "read", { admin, username: missing }, "ObjectNotFound");
});

async function markerFound(container, marker) {
  try {
    await execFileAsync("docker", ["exec", container, "grep", "-Fq", marker,
      "/usr/openam/config/openam/log/IdentityServicesE2E.access"], { timeout: 5_000 });
    return true;
  } catch {
    // An execFile error includes the command line. Keep the marker out of the report.
    return false;
  }
}

test("IdentityServices log writes the marker to the IDP file log", async ({ page, admin }) => {
  const container = process.env.OPENAM_IDP_CONTAINER;
  if (!container) throw new Error("Set OPENAM_IDP_CONTAINER to the disposable OpenAM container name");
  const response = await rest("Check file logging", OPENAM_BASE + "/json/global-config/services/logging", {
    method: "GET", token: admin, version: "resource=1.0,protocol=1.0",
  });
  const { general } = await readJson(response, "logging settings");
  expect(general.type).toBe("File");
  expect(general.status).toBe("ACTIVE");

  const marker = "soap-" + randomUUID();
  await checkSoap(page, "log", { admin, marker });
  await expect.poll(() => markerFound(container, marker), {
    message: "IdentityServices log marker found", timeout: 15_000,
  }).toBe(true);
  console.log("IdentityServices log marker found: true");
});
