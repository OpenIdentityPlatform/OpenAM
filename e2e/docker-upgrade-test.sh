#!/usr/bin/env bash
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

candidate_image=${1:?Usage: docker-upgrade-test.sh CANDIDATE_IMAGE CANDIDATE_COMMIT}
candidate_commit=${2:?Candidate commit is required}
source_image=docker.io/openidentityplatform/openam:latest
config_dir=/usr/openam/config
logs='container-logs/upgrade'
network=openam-upgrade-$$
volume="$network-data"
source_container="$network-source"
candidate_container="$network-candidate"
hostname=upgrade.example.org
server_url="http://$hostname:8080"
base_url="$server_url/openam"
realm=upgradecheck
user=upgradecheckuser
mail=upgradecheck@example.org
admin_password=upgrade-admin-password
user_password=upgrade-user-password
realm_id=$(printf '/%s' "$realm" | base64 | tr -d '=\n')
realm_url="$base_url/json/realms/root/realms/$realm"
realms_url="$base_url/json/global-config/realms"
config_api=resource=1.0,protocol=1.0
user_api=resource=3.0,protocol=2.1

docker pull "$source_image"
source_id=$(docker image inspect --format '{{.Id}}' "$source_image")
source_digest=$(docker image inspect --format '{{index .RepoDigests 0}}' "$source_image")
candidate_id=$(docker image inspect --format '{{.Id}}' "$candidate_image")
echo "Source image: $source_image ($source_digest)"
echo "Candidate commit: $candidate_commit ($candidate_image, $candidate_id)"
if [[ "$source_id" == "$candidate_id" ]]; then
  echo "The source and candidate resolved to the same image." >&2
  exit 1
fi

wait_for_openam() {
  local container=$1 status
  local deadline=$((SECONDS + ${2:-180}))
  while (( SECONDS < deadline )); do
    status=$(docker inspect --format '{{.State.Status}}/{{.State.Health.Status}}' "$container")
    case "$status" in
      running/healthy) return 0 ;;
      running/*) sleep 3 ;;
      *) break ;;
    esac
  done
  echo "$container did not become healthy ($status)." >&2
  return 1
}

start_openam() {
  local container=$1 image=$2
  docker run --detach --memory=2g --name "$container" --network "$network" \
    --hostname "$hostname" --network-alias "$hostname" \
    --mount "type=volume,source=$volume,target=$config_dir" "$image"
  wait_for_openam "$container" "${3:-180}"
}

war_version() {
  docker exec "$1" sh -c 'sed -n "s/^Implementation-Version: //p" "$CATALINA_HOME/webapps/$OPENAM_PATH/META-INF/MANIFEST.MF"' |
    tr -d '\r'
}

authenticate() {
  local container=$1 url=$2 login=$3 password=$4
  docker exec "$container" curl -fsS --max-time 25 -H 'Content-Type: application/json' \
    -H 'Accept-API-Version: resource=2.0,protocol=1.0' -H "X-OpenAM-Username: $login" \
    -H "X-OpenAM-Password: $password" -d '{}' "$url"
}

admin_request() {
  local container=$1 version=$2
  shift 2
  docker exec "$container" curl -fsS --max-time 25 -H 'Content-Type: application/json' \
    -H "Accept-API-Version: $version" -H "iPlanetDirectoryPro: $admin_token" "$@"
}

admin_login() {
  authenticate "$1" "$base_url/json/authenticate" amadmin "$admin_password" |
    jq -er '.tokenId | select(type == "string" and length > 0)'
}

verify_fixture() {
  local container=$1
  admin_request "$container" "$config_api" "$realms_url/$realm_id" |
    jq -e --arg realm "$realm" '.name == $realm and .active == true'
  admin_request "$container" "$user_api" "$realm_url/users/$user" |
    jq -e --arg user "$user" --arg mail "$mail" '._id == $user and (.mail | index($mail)) != null'
  authenticate "$container" "$realm_url/authenticate" "$user" "$user_password" |
    jq -e --arg realm "/$realm" '.realm == $realm and (.tokenId | type == "string" and length > 0)'
}

save_upgrade_report() {
  local report
  report=$(docker exec "$candidate_container" find "$config_dir" -type f \
    -path '*/upgrade/upgradereport.*' -size +0c -print -quit) || return
  [[ -n "$report" ]] || return 1
  docker cp "$candidate_container:$report" "$logs/"
}

cleanup() {
  local result=$? container file
  if (( result != 0 )); then
    save_upgrade_report 2>/dev/null || true
    for container in "$source_container" "$candidate_container"; do
      if docker container inspect "$container" >/dev/null 2>&1; then
        docker logs "$container" > "$logs/$container.log" 2>&1 || true
        for file in amUpgrade amSetupServlet; do
          docker cp "$container:$config_dir/openam/debug/$file" "$logs/$container-$file.log" 2>/dev/null || true
        done
      fi
    done
  fi
  docker rm -f "$source_container" "$candidate_container" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  docker volume rm "$volume" >/dev/null 2>&1 || true
}

mkdir -p "$logs"
trap cleanup EXIT
docker network create --internal "$network"
docker volume create "$volume"

start_openam "$source_container" "$source_id"
source_version=$(war_version "$source_container")
test -n "$source_version"
echo "Source OpenAM version: $source_version"

docker exec -i -w /usr/openam/ssoconfiguratortools "$source_container" bash -c '
  cat > /tmp/upgrade-ci-setup.properties
  exec timeout 3m java -jar openam-configurator-tool*.jar --file /tmp/upgrade-ci-setup.properties
' <<CONFIG 2>&1 | tee "$logs/source-setup.log"
ACCEPT_LICENSES=true
SERVER_URL=$server_url
DEPLOYMENT_URI=/openam
BASE_DIR=$config_dir
locale=en_US
PLATFORM_LOCALE=en_US
AM_ENC_KEY=
ADMIN_PWD=$admin_password
AMLDAPUSERPASSWD=upgrade-bind-password
COOKIE_DOMAIN=example.org
DATA_STORE=embedded
DIRECTORY_SSL=SIMPLE
DIRECTORY_SERVER=$hostname
DIRECTORY_PORT=50389
DIRECTORY_ADMIN_PORT=4444
DIRECTORY_JMX_PORT=1689
ROOT_SUFFIX=dc=openam,dc=openidentityplatform,dc=org
DS_DIRMGRDN=cn=Directory Manager
DS_DIRMGRPASSWD=upgrade-directory-password
CONFIG

admin_token=$(admin_login "$source_container")
admin_request "$source_container" "$config_api" \
  -d "{\"name\":\"$realm\",\"parentPath\":\"/\",\"active\":true,\"aliases\":[]}" "$realms_url?_action=create" |
  jq -e --arg realm "$realm" '.name == $realm'
admin_request "$source_container" "$user_api" \
  -d "{\"username\":\"$user\",\"userpassword\":\"$user_password\",\"mail\":\"$mail\",\"sn\":\"CI\",\"cn\":\"Upgrade CI\"}" \
  "$realm_url/users?_action=create" | jq -e --arg user "$user" '._id == $user'
verify_fixture "$source_container"
echo "Verified the realm, user, and sign-in on $source_version"

docker stop --time 30 "$source_container"
start_openam "$candidate_container" "$candidate_id" 600
candidate_version=$(war_version "$candidate_container")
test -n "$candidate_version"

if ! save_upgrade_report; then
  echo "The candidate did not complete the upgrade during startup." >&2
  exit 1
fi
admin_token=$(admin_login "$candidate_container")
verify_fixture "$candidate_container"
echo "Verified automatic upgrade from $source_version to $candidate_version"

docker restart --time 30 "$candidate_container"
wait_for_openam "$candidate_container"
admin_token=$(admin_login "$candidate_container")
verify_fixture "$candidate_container"
docker logs "$candidate_container" > "$logs/candidate.log" 2>&1
if [[ $(grep -Fxc 'Upgrade Complete.' "$logs/candidate.log") != 1 ]]; then
  echo "The candidate must complete exactly one upgrade across both starts." >&2
  exit 1
fi
echo "Verified the realm, user, and sign-in after restarting $candidate_version"
