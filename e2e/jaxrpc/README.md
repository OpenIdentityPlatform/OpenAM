# OpenAM SOAP end-to-end tests

Use a disposable OpenAM IDP. Follow the [Client SDK build instructions](../clientsdk/README.md#select-the-build-artifacts)
to rebuild the pinned JAX-RPC RI revision with JDK 11 after the CI artifact expires.
Set `OPENAM_BUILD_DIR` to the build root containing `openam-server/` and
`openam-distribution/`. Continue through the [single-container setup](../clientsdk/README.md#start-a-single-openam-container)
to run the WAR with embedded OpenDJ. Keep `OPENAM_BASE_URL`, `OPENAM_ROOT_SUFFIX`, `OPENAM_ADMIN_USER`
and `OPENAM_ADMIN_PASS` set. The administrator needs permission to manage users
in `/`, read identities, configure logging and write to the selected log.

Set up the administration tools once on a fresh IDP and enable file logging
before starting Playwright. Use the actual container name if it differs from
the SDK example. The command passes the administrator password on stdin.

```sh
export OPENAM_IDP_CONTAINER=openam-clientsdk-baseline
docker exec -w /usr/openam/ssoadmintools "$OPENAM_IDP_CONTAINER" \
  ./setup -p /usr/openam/config --acceptLicense >/dev/null 2>&1
printf '%s\n' "$OPENAM_ADMIN_PASS" | docker exec -i \
  -w /usr/openam/ssoadmintools/openam/bin "$OPENAM_IDP_CONTAINER" sh -ec '
    password=$(mktemp)
    trap "rm -f $password" EXIT
    cat > "$password"
    chmod 400 "$password"
    ./ssoadm set-attr-defs -s iPlanetAMLoggingService -t Global -u "$1" -f "$password" \
      -a logstatus=ACTIVE iplanet-am-logging-type=File >/dev/null 2>&1
  ' sh "$OPENAM_ADMIN_USER"
```

Run from `e2e/` with Node.js and access to the Docker daemon that runs the IDP.

```sh
npm install --no-save @playwright/test
npx playwright install chromium
npx playwright test jaxrpc --reporter=list
```

The main CI run sets `OPENAM_IDP_CONTAINER=openam-idp` and runs the same tests
alongside the SDK and UI suites. The SOAP tests use their own REST fixtures.

## IdentityServices contract

The [request and response fixtures](identityservices/) record the SOAP 1.1
contract observed on [RI build 811650b9ac](https://github.com/OpenIdentityPlatform/OpenAM/actions/runs/50085410714).
Each POST uses an empty `SOAPAction`. The five successful operations return HTTP
200. A logged-out session in `attributesRequest` and an absent user in `read`
return HTTP 500 with `TokenExpired` and `ObjectNotFound` respectively.
The WSDL test follows each operation's input and output message references
to their parts and compares the element names with the corresponding SOAP
body fixtures by namespace and local name. Session IDs and
fixture values replace placeholders in memory. Traces, screenshots and video
are disabled for these exchanges because `attributesResponse` echoes the token.

If profile creation fails, cleanup retries the lookup for up to five seconds.
It deletes only a user with the expected realm, username and unique `cn` marker.
If cleanup remains unconfirmed, the failure includes the generated username for inspection.

The SOAP checks and authenticated REST calls use the SSO cookie name from
`/json/serverinfo/*`. Set `OPENAM_LB_COOKIE_NAME` to match
`com.iplanet.am.lbcookie.name` if it differs from the default `amlbcookie`.
Use `OPENAM_LB_COOKIE_NAME=''` for an explicitly empty property, which produces
an empty second `<return>`. Use `OPENAM_LB_COOKIE_NAME='<absent>'` when the
property is absent and only the SSO cookie is returned.

## File logging

The test checks for `File` and `ACTIVE` through
`/json/global-config/services/logging`. Keep the default log directory.
Logging stays active for the lifetime of the disposable IDP. Remove the
container after testing as described in the SDK setup.

The `log` request uses an authorized administrator session as the application
token. After checking `logResponse`, the test runs `grep -Fq` inside the IDP
container against `/usr/openam/config/openam/log/IdentityServicesE2E.access`.
Only the search result appears in the report. If the marker check fails,
check Docker access, the container name and the configured log directory.
To check that the file is readable without printing log records, run

```sh
docker exec "$OPENAM_IDP_CONTAINER" test -r /usr/openam/config/openam/log/IdentityServicesE2E.access
```
