# Client SDK end-to-end tests

The suite runs the Client SDK from the OpenAM distribution in a fresh JDK 11 process for each case.

1. Read the saved configuration of a disposable realm through the SOAP address returned by the Naming Service.
2. Return the recorded HTTP 500 SOAP fault for that exact read after validating the session. Require the SDK to throw `SMSException` with the fixture's `userAlreadyExist` error code.
3. Create a user, find it by name and universal ID, update and reread an attribute, then change the password in the user's own session. Verify that the new password works and the old one fails. Delete the user and confirm absence by both a direct check and a successful empty search.

The tests check the SOAP calls through a loopback proxy and verify logout on the server. The user lifecycle case matches each operation on `POST /jaxrpc/DirectoryManagerIF` to the expected session, user and realm.

## Select the build artifacts

Use the WAR, distribution ZIP and configurator ZIP from the same JDK 11 build. The JAX-RPC RI baseline from [Build 50085410714](https://github.com/OpenIdentityPlatform/OpenAM/actions/runs/50085410714) includes the standalone SDK fixes for [user creation](https://github.com/OpenIdentityPlatform/OpenAM/issues/1302) and [password changes](https://github.com/OpenIdentityPlatform/OpenAM/issues/1307). Run these commands from the root of the checkout containing the tests.

```sh
export CLIENTSDK_ARTIFACTS=$(mktemp -d)
export OPENAM_WAR_REVISION=811650b9ac659f193a99f264816410ea22e66354
export OPENAM_TEST_REVISION=$(git rev-parse HEAD)
```

### Rebuild the RI baseline

With Git, Maven and JDK 11 on `PATH`, set `JAVA_HOME` to JDK 11 and build in a separate checkout. The local clone requires a full checkout containing the pinned commit. Keep running the tests from the original checkout.

```sh
export OPENAM_BUILD_DIR="$CLIENTSDK_ARTIFACTS/ri"
git clone --no-checkout . "$OPENAM_BUILD_DIR"
git -C "$OPENAM_BUILD_DIR" checkout --detach "$OPENAM_WAR_REVISION"
(
  cd "$OPENAM_BUILD_DIR" &&
  MAVEN_OPTS=-Xmx6g mvn --batch-mode -DskipTests -pl :openam-distribution-kit -am package
)
```

`OPENAM_BUILD_DIR` points to the build root containing `openam-server/target/OpenAM-*.war`, `openam-distribution/openam-distribution-kit/target/OpenAM-*.zip` and `openam-distribution/openam-distribution-ssoconfiguratortools/target/SSOConfiguratorTools-*.zip`. If you already have the extracted `ubuntu-latest-11` artifact, skip the build and set `OPENAM_BUILD_DIR` to its absolute path with this directory structure intact.

Local runs require both revisions as full 40-character lowercase commit SHAs. For a different build, set `OPENAM_WAR_REVISION` to its source revision. In CI, `Download artifacts` extracts `ubuntu-latest-11` into `$GITHUB_WORKSPACE`. After the image build, the workflow checks out the tests and SOAP fixtures into `playwright-src/` and runs Playwright from `playwright-src/e2e`. The SDK suite reads the original WAR and distribution ZIP from `$GITHUB_WORKSPACE` through `OPENAM_BUILD_DIR` and reports `GITHUB_SHA` for both revisions.

## Start a single OpenAM container

Use a disposable local OpenAM instance over HTTP. The JVM uses a loopback HTTP proxy and retains the OpenAM server address advertised by Naming. Resolve `openam.example.org` to `127.0.0.1` on your host and keep port 8080 free. The bind mounts install the selected WAR and configurator into the OpenAM Docker image. Set the test administrator credentials to the ones you use during configuration. The SDK also uses these credentials for its application login when it initializes the configuration client.

The administrator must be able to create and remove child realms under `/`, write realm configuration and manage users. Each new realm needs a writable user store, username/password authentication and permission for users to change their own password. The embedded OpenDJ setup below provides these defaults. The suite creates a separate realm per case and generates a unique username and passwords for the lifecycle case.

```sh
export OPENAM_BASE_URL=http://openam.example.org:8080/openam
export OPENAM_ROOT_SUFFIX=dc=openam,dc=openidentityplatform,dc=org
export OPENAM_ADMIN_USER=amadmin
export OPENAM_ADMIN_PASS=ampassword

set -- "$OPENAM_BUILD_DIR"/openam-server/target/OpenAM-*.war
war="$1"
mkdir "$CLIENTSDK_ARTIFACTS/configurator"
unzip -q "$OPENAM_BUILD_DIR/openam-distribution/openam-distribution-ssoconfiguratortools/target/"*.zip \
  -d "$CLIENTSDK_ARTIFACTS/configurator"
docker run -d --name openam-clientsdk-baseline --hostname openam.example.org --memory=2g \
  -p 127.0.0.1:8080:8080 \
  --mount "type=bind,source=$war,target=/usr/local/tomcat/webapps/openam.war,readonly" \
  --mount "type=bind,source=$CLIENTSDK_ARTIFACTS/configurator,target=/tmp/clientsdk-configurator,readonly" \
  openidentityplatform/openam:latest
```

Wait for `curl -fsS "$OPENAM_BASE_URL/isAlive.jsp"` to succeed, then run the configurator. The same container hosts the OpenAM server and the embedded OpenDJ stores.

```sh
docker exec -i openam-clientsdk-baseline sh -c '
  umask 077
  cat > /tmp/clientsdk-install.properties
  java -jar /tmp/clientsdk-configurator/openam-configurator-tool*.jar \
    --file /tmp/clientsdk-install.properties
  result=$?
  rm -f /tmp/clientsdk-install.properties
  exit "$result"
' <<CONFIG
ACCEPT_LICENSES=true
SERVER_URL=http://openam.example.org:8080
DEPLOYMENT_URI=/openam
BASE_DIR=/usr/openam/config
locale=en_US
PLATFORM_LOCALE=en_US
ADMIN_PWD=$OPENAM_ADMIN_PASS
AMLDAPUSERPASSWD=password
COOKIE_DOMAIN=example.org
DATA_STORE=embedded
DIRECTORY_SSL=SIMPLE
DIRECTORY_SERVER=openam.example.org
DIRECTORY_PORT=50389
DIRECTORY_ADMIN_PORT=4444
DIRECTORY_JMX_PORT=1689
ROOT_SUFFIX=$OPENAM_ROOT_SUFFIX
DS_DIRMGRDN=cn=Directory Manager
DS_DIRMGRPASSWD=password
CONFIG
```

## Run all three cases

Run from `e2e/` with Bash, Maven, Python 3, jq and JDK 11 available. Set `JAVA_HOME` to JDK 11 or put its `java` on `PATH`. Install `@playwright/test` if the checkout has no npm dependencies.

Before the first case starts, Playwright runs `prepare-artifacts.sh` in both local runs and CI. The script checks the standalone WAR against the distribution ZIP and extracts `openam/ClientSDK-<version>.jar`. The WAR, ZIP and JAR filenames and the SDK manifest must agree on the version. To distinguish builds of the same version, the script compares `Revision` and `Build-Time` in the SDK manifest with those in `WEB-INF/lib/openam-core-<version>.jar` inside the WAR. The script also obtains the Jakarta Servlet API JAR with Maven. Playwright shares the prepared paths and checksums across cases in the same worker and removes the temporary artifacts when the worker finishes.

```sh
cd e2e
npm install --no-save @playwright/test
npx playwright test clientsdk --reporter=list
```

The report shows the SDK version and SHA-256, the WAR revision and SHA-256 from the build artifact, the test revision, topology, HTTP metadata, and the outcome of each check.

If the JVM stops early, Playwright closes the registered sessions and checks the user in the test realm. It deletes a remaining user only if the realm, username and unique `cn` marker match. If cleanup cannot be verified, the test fails and identifies the retained realm for inspection. When finished, use `docker rm -f openam-clientsdk-baseline` to remove the disposable instance.
