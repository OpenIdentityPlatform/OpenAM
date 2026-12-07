#!/usr/bin/env bash
#
# The contents of this file are subject to the terms of the Common Development and
# Distribution License (the License). You may not use this file except in compliance with the
# License.
#
# You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
# specific language governing permission and limitations under the License.
#
# When distributing Covered Software, include this CDDL Header Notice in each file and include
# the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
# Header, with the fields enclosed by brackets [] replaced by your own identifying
# information: "Portions copyright [year] [name of copyright owner]".
#
# Copyright 2026 3A Systems, LLC.

set -euo pipefail

: "${OPENAM_IMAGE:?Set OPENAM_IMAGE to the OpenAM build to test}"

e2e_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
container=$(docker run --detach --hostname openam.example.org --publish 127.0.0.1:8080:8080 \
    --env 'JAVA_TOOL_OPTIONS=-Dssoadm.disabled=false -Dorg.openidentityplatform.com.iplanet.am.sdk.cache.maxTime=120' \
    "$OPENAM_IMAGE")
cleanup() {
    local status=$?
    if ((status != 0)); then
        {
            docker logs --tail 80 "$container"
            docker inspect --format '{{if .State.Health}}{{range .State.Health.Log}}{{println .End "exit" .ExitCode .Output}}{{end}}{{end}}' "$container"
        } 2>&1 | grep -Eiv 'password|passwd|pwd|authorization|cookie|secret|token|AM_ENC_KEY' >&2 || true
    fi
    docker stop "$container" > /dev/null || true
    docker rm --force "$container" > /dev/null || true
    exit "$status"
}
trap cleanup EXIT

for ((attempt = 0; attempt < 90; attempt++)); do
    health=$(docker inspect --format '{{if .State.Running}}{{.State.Health.Status}}{{else}}stopped{{end}}' "$container")
    if [[ $health == healthy || $health == stopped ]]; then
        break
    fi
    sleep 2
done
if [[ $health != healthy ]]; then
    echo "OpenAM did not become healthy" >&2
    exit 1
fi

docker exec -i -w /usr/openam/ssoconfiguratortools "$container" bash -c \
    'cat > activity-cache.properties && exec java -jar openam-configurator-tool*.jar --file activity-cache.properties' <<'EOF'
ACCEPT_LICENSES=true
SERVER_URL=http://openam.example.org:8080
DEPLOYMENT_URI=/openam
BASE_DIR=/usr/openam/config
locale=en_US
PLATFORM_LOCALE=en_US
AM_ENC_KEY=
ADMIN_PWD=ampassword
AMLDAPUSERPASSWD=password
COOKIE_DOMAIN=example.org
DATA_STORE=embedded
DIRECTORY_SSL=SIMPLE
DIRECTORY_SERVER=localhost
DIRECTORY_PORT=50389
DIRECTORY_ADMIN_PORT=5444
DIRECTORY_JMX_PORT=1689
ROOT_SUFFIX=dc=openam,dc=example,dc=org
DS_DIRMGRDN=cn=Directory Manager
DS_DIRMGRPASSWD=password
EOF

cd "$e2e_dir"
OPENAM_BASE_URL=http://openam.example.org:8080/openam \
OPENAM_ADMIN_USER=amadmin OPENAM_ADMIN_PASS=ampassword OPENAM_ACTIVITY_CACHE_CONTAINER="$container" \
    npx --no-install playwright test idrepo --workers=1 --reporter=list
