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

if [[ ${OPENAM_AUTO_UPGRADE:-true} != true ]]; then
    exec "$@"
fi

command=${1:-}
case ${command##*/} in
    openam-https.sh) ;;
    catalina.sh)
        if [[ ${2:-} != run && "${2:-} ${3:-}" != 'jpda run' ]]; then
            exec "$@"
        fi
        ;;
    *) exec "$@" ;;
esac

fail() {
    echo "$*" >&2
    exit 1
}

version_number() {
    if [[ $1 =~ ([0-9]+\.[0-9]+\.[0-9]+) ]]; then
        printf '%s\n' "${BASH_REMATCH[1]}"
    fi
}

pending_file="$OPENAM_DATA_DIR/.docker-upgrade-pending"
if [[ -e "$pending_file" ]]; then
    fail "An earlier automatic OpenAM upgrade did not finish. Check the container logs and restore the pre-upgrade data before retrying."
fi

installed_version_file="$OPENAM_DATA_DIR/.version"
if [[ ! -s "$OPENAM_DATA_DIR/boot.json" || ! -s "$installed_version_file" ]]; then
    exec "$@"
fi

is_forward_upgrade() {
    [[ -n "$1" && -n "$2" && "$1" != "$2" ]] && printf '%s\n' "$1" "$2" | sort -VC
}

installed_version=$(version_number "$(<"$installed_version_file")")
image_version=$(version_number "$(< /usr/openam/war-version)")
if ! is_forward_upgrade "$installed_version" "$image_version"; then
    exec "$@"
fi

# Serialize migrations that use the same persistent volume.
exec 9>"$OPENAM_DATA_DIR/.docker-upgrade-lock"
flock -n 9 || fail "An automatic OpenAM upgrade is already running on this volume."
if [[ -e "$pending_file" ]]; then
    fail "An earlier automatic OpenAM upgrade left $pending_file."
fi

temp_dir=$(mktemp -d)
tomcat_pid=
cli_pid=
log_pid=
stop_process() {
    local pid=$1
    if [[ -n "$pid" ]]; then
        kill -TERM "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    fi
}

cleanup() {
    stop_process "$cli_pid"
    stop_process "$log_pid"
    stop_process "$tomcat_pid"
    rm -rf "$temp_dir"
}

trap cleanup EXIT
trap 'exit 143' TERM
trap 'exit 130' INT

# The application connectors stay closed until the migration is complete.
server_url=http://127.0.0.1:18080
base_url="$server_url/$OPENAM_PATH"
"$CATALINA_HOME/bin/catalina.sh" run -config "$CATALINA_HOME/conf/server-upgrade.xml" &
tomcat_pid=$!

deadline=$((SECONDS + 600))
while true; do
    status=$(curl --noproxy '*' -s -o /dev/null -w '%{http_code}' --max-time 3 "$base_url/isAlive.jsp") || status=
    if [[ "$status" == 200 || "$status" == 302 ]]; then
        break
    fi
    if ! kill -0 "$tomcat_pid" 2>/dev/null || (( SECONDS >= deadline )); then
        fail "OpenAM did not start for automatic upgrade."
    fi
    sleep 2
done

# The config store can already be upgraded even when the local version file is older.
response=$(curl --noproxy '*' -sS -o "$temp_dir/upgrade.html" -w '%{http_code} %{redirect_url}' \
    --max-time 30 "$base_url/config/upgrade/upgrade.htm")
case "$response" in
    "302 $base_url"|"302 $base_url/")
        [[ "$status" == 200 ]] || fail "Could not confirm a healthy OpenAM configuration store."
        ;;
    '200 ')
        grep -Fq 'id="upgradeButton"' "$temp_dir/upgrade.html" ||
            fail "OpenAM did not present a ready upgrade wizard."
        # The wizard renders the LDAP-backed version before the target version.
        current_version=$(awk '
            /id="content" class="tabContent summary"/ { details = 1 }
            details && /<br[[:space:]]*\/>/ { print; exit }
        ' "$temp_dir/upgrade.html")
        current_version=$(version_number "$current_version")
        is_forward_upgrade "$current_version" "$image_version" ||
            fail "OpenAM did not confirm an older configuration store version."
        echo "Automatically upgrading OpenAM from $current_version to $image_version."
        printf '%s -> %s\n' "$current_version" "$image_version" > "$pending_file"
        cat > "$temp_dir/upgrade.properties" <<CONFIG
ACCEPT_LICENSES=true
SERVER_URL=$server_url
DEPLOYMENT_URI=/$OPENAM_PATH
CONFIG
        mkfifo "$temp_dir/upgrade-output"
        tee "$temp_dir/upgrade.log" < "$temp_dir/upgrade-output" &
        log_pid=$!
        (
            cd /usr/openam/ssoconfiguratortools
            tool=(openam-upgrade-tool-*.jar)
            [[ ${#tool[@]} == 1 && -f "${tool[0]}" ]] ||
                fail "Expected one packaged OpenAM upgrade tool."
            exec timeout --kill-after=30s "${OPENAM_AUTO_UPGRADE_TIMEOUT:-1h}" \
                java -cp "${tool[0]}:lib/*" org.forgerock.openam.setup.Main --file "$temp_dir/upgrade.properties"
        ) > "$temp_dir/upgrade-output" 2>&1 &
        cli_pid=$!
        cli_status=0
        wait "$cli_pid" || cli_status=$?
        cli_pid=
        wait "$log_pid"
        log_pid=
        (( cli_status == 0 )) || fail "Automatic OpenAM upgrade failed (exit $cli_status)."
        grep -Fxq 'Upgrade Complete.' "$temp_dir/upgrade.log" ||
            fail "The OpenAM upgrade tool did not report completion."
        upgraded_version=$(version_number "$(<"$installed_version_file")")
        [[ "$upgraded_version" == "$image_version" ]] ||
            fail "OpenAM did not persist the target version after the upgrade."
        rm -f "$pending_file"
        ;;
    *) fail "OpenAM returned an unexpected response while checking for an upgrade ($response)." ;;
esac

stop_process "$tomcat_pid"
tomcat_pid=
cleanup
trap - EXIT TERM INT
exec 9>&-
exec "$@"
