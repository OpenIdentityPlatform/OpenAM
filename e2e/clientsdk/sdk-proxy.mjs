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

import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { readFile } from "node:fs/promises";
import { createServer, request as httpRequest } from "node:http";

const MAX_MESSAGE_BYTES = 8 * 1024 * 1024;
const readFault = new URL(
  "../../openam-core/src/test/resources/com/sun/identity/jaxrpc/golden/SMSObjectIF/read__faultSMSException.response.xml",
  import.meta.url,
);

async function messageBody(stream, limit = MAX_MESSAGE_BYTES) {
  const chunks = [];
  let size = 0;
  for await (const chunk of stream) {
    size += chunk.length;
    if (size > limit) throw new Error("SDK proxy message exceeds size limit");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

function headersForForwarding(headers) {
  const result = { ...headers };
  const connectionHeaders = String(headers.connection ?? "").toLowerCase().split(/\s*,\s*/);
  for (const name of ["connection", "content-length", "host", "keep-alive", "proxy-connection",
    "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade",
    ...connectionHeaders]) {
    delete result[name];
  }
  return result;
}

function xmlText(value) {
  const entities = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };
  return value?.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/g, (_, entity) =>
    entity.startsWith("#") ? String.fromCodePoint(entity[1] === "x"
      ? Number.parseInt(entity.slice(2), 16) : Number(entity.slice(1))) : entities[entity]);
}

function readArguments(body) {
  // SOAPClient.encodeMessage uses these elements for the RI RPC/encoded read operation.
  const xml = body.toString("utf8");
  const read = /<ans1:read xmlns:ans1="http:\/\/isp\.com\/wsdl">([^]*?)<\/ans1:read>/.exec(xml);
  if (!read) return {};
  return {
    token: xmlText(/<String_1\b[^>]*>([^<]*)<\/String_1>/.exec(read[1])?.[1]),
    dn: xmlText(/<String_2\b[^>]*>([^<]*)<\/String_2>/.exec(read[1])?.[1]),
  };
}

// String_1..3 identify the caller, type and target. The realm's position
// depends on the signature in IdRemoteServicesImpl.
const realmArgument = new Map([
  ["create_idrepo", 5], ["search2_idrepo", 11], ["setAttributes2_idrepo", 6],
  ["getAttributes1_idrepo", 5], ["getAttributes2_idrepo", 4], ["changePassword_idrepo", 6],
  ["delete_idrepo", 4], ["isExists_idrepo", 4],
]);

function directoryCall(body, identity, phase, admin, initial) {
  const xml = body.toString("utf8");
  const operation = /<ans1:(\w+) xmlns:ans1="http:\/\/isp\.com\/wsdl">/.exec(xml)?.[1];
  if (!realmArgument.has(operation)) return;
  const argument = (i) => xmlText(new RegExp("<String_" + i + "\\b[^>]*>([^<]*)</String_" + i + ">").exec(xml)?.[1]);
  const caller = operation === "changePassword_idrepo" ? initial : admin;
  return {
    phase, operation, sameSession: Boolean(caller && argument(1) === caller),
    sameUser: argument(2) === "user" && argument(3) === identity.name,
    sameRealm: argument(realmArgument.get(operation))?.toLowerCase() === identity.realmDn.toLowerCase(),
  };
}

function requestOpenAm(url, method, headers, body) {
  return new Promise((resolve, reject) => {
    const outgoing = httpRequest(url, { method, headers, signal: AbortSignal.timeout(15_000) }, resolve);
    outgoing.on("error", reject);
    outgoing.end(body);
  });
}

function smsEndpoint(body, upstream, basePath) {
  const xml = body.toString("utf8");
  const attribute = /<Attribute name="iplanet-am-naming-jaxrpc-url" value="([^"]+)"/;
  const advertised = xmlText(attribute.exec(xml)?.[1]);
  if (!advertised) return;
  const port = upstream.port || "80";
  const endpoint = new URL(advertised.replaceAll("%protocol", upstream.protocol.slice(0, -1))
    .replaceAll("%host", upstream.hostname).replaceAll("%port", port).replaceAll("%uri", basePath));
  if (endpoint.origin === upstream.origin && endpoint.pathname.endsWith("/") && !endpoint.search
      && !endpoint.hash && !endpoint.username && !endpoint.password) {
    return new URL("SMSObjectIF", endpoint).href;
  }
}

export async function startSdkProxy(baseUrl, targetDn, rejectRead, identity) {
  const fault = rejectRead ? await readFile(readFault) : null;
  const upstream = new URL(baseUrl);
  const basePath = upstream.pathname.replace(/\/$/, "");
  const namingPath = basePath + "/namingservice";
  const smsPath = basePath + "/jaxrpc/SMSObjectIF";
  const directoryPath = basePath + "/jaxrpc/DirectoryManagerIF";
  const allowedEndpoints = [
    namingPath,
    basePath + "/authservice",
    basePath + "/sessionservice",
    smsPath,
    directoryPath,
  ].map(path => new URL(upstream.origin + path));
  const naming = [];
  const reads = [];
  const directory = [];
  const userSessions = new Map();
  let phase;
  const bootstrapSessions = new Set();
  const registrationPath = "/.clientsdk/" + randomUUID();
  let session;
  let adminValidated = false;
  let advertisedEndpoint;

  const pending = new Set();
  const server = createServer((request, response) => {
    const task = handleRequest(request, response);
    pending.add(task);
    task.finally(() => pending.delete(task));
  });

  async function handleRequest(request, response) {
    let observation;
    try {
      if (request.method === "POST" && request.url.startsWith(registrationPath)) {
        const role = request.url.slice(registrationPath.length);
        const token = (await messageBody(request, 4096)).toString("utf8");
        if (!/^[!-~]{1,4096}$/.test(token)) {
          response.writeHead(400).end();
          return;
        }
        if (!role && !session) {
          session = token;
        } else if (identity && ["/initial", "/replacement", "/previous"].includes(role)
            && !userSessions.has(role.slice(1))) {
          userSessions.set(role.slice(1), token);
        } else {
          response.writeHead(400).end();
          return;
        }
        response.writeHead(204).end();
        return;
      }

      const requested = new URL(request.url, upstream);
      const url = allowedEndpoints.find(endpoint => endpoint.href === requested.href);
      if (!url) {
        response.writeHead(400).end();
        return;
      }

      if (url.pathname === namingPath) {
        observation = { method: request.method, path: url.pathname, advertisedSms: false };
        naming.push(observation);
      }
      const body = await messageBody(request);
      if (identity && phase && request.method === "POST" && url.pathname === directoryPath) {
        const call = directoryCall(body, identity, phase, session, userSessions.get("initial"));
        if (call) {
          observation = { method: request.method, path: url.pathname, ...call };
          directory.push(observation);
        }
      }
      if (request.method === "POST" && url.pathname === smsPath) {
        const { token, dn } = readArguments(body);
        if (adminValidated && dn?.toLowerCase() === "o=am_jaxrpc_version" && token && token !== session) {
          // The SDK's application session is tracked for cleanup only.
          bootstrapSessions.add(token);
        }
        if (dn?.toLowerCase() === targetDn.toLowerCase()) {
          observation = {
            method: request.method, path: url.pathname, operation: "read",
            sameSession: Boolean(session && token === session),
            rejectedByProxy: false, advertisedEndpoint: advertisedEndpoint === url.href,
          };
          reads.push(observation);
          if (fault && adminValidated && observation.sameSession && observation.advertisedEndpoint) {
            observation.rejectedByProxy = true;
            response.writeHead(500, { "Content-Type": "text/xml; charset=utf-8" }).end(fault);
            return;
          }
        }
      }

      const headers = headersForForwarding(request.headers);
      headers["accept-encoding"] = "identity";
      if (body.length) headers["content-length"] = body.length;
      const upstreamResponse = await requestOpenAm(url, request.method, headers, body);
      const status = upstreamResponse.statusCode;
      const responseBody = await messageBody(upstreamResponse);
      if (url.pathname === namingPath) {
        const discovered = status === 200 ? smsEndpoint(responseBody, upstream, basePath) : undefined;
        if (discovered) advertisedEndpoint = discovered;
        observation.advertisedSms = discovered === upstream.origin + smsPath;
      }
      const responseHeaders = headersForForwarding(upstreamResponse.headers);
      responseHeaders["content-length"] = responseBody.length;
      response.writeHead(status, responseHeaders).end(responseBody);
    } catch {
      response.writeHead(502).end();
    } finally {
      if (observation) observation.status = response.statusCode;
    }
  }
  server.listen(0, "127.0.0.1");
  try {
    await once(server, "listening");
  } catch {
    throw new Error("SDK proxy could not listen on loopback");
  }
  const port = server.address().port;
  return {
    port, naming, reads, directory, userSessions,
    setPhase(name) {
      phase = name;
    },
    registrationUrl: "http://127.0.0.1:" + port + registrationPath,
    getSession() {
      return session;
    },
    getBootstrapSessions() {
      return [...bootstrapSessions];
    },
    confirmAdminSession() {
      adminValidated = true;
    },
    async close() {
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections();
      await closed;
      // The JVM can disconnect while OpenAM is still processing create_idrepo.
      await Promise.all(pending);
      session = undefined;
      userSessions.clear();
      bootstrapSessions.clear();
    },
  };
}
