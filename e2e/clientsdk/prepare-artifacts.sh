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

build_dir="$1"
output_dir="$2"
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

metadata="$(python3 "$script_dir/prepare-artifacts.py" prepare "$build_dir" "$output_dir/sdk")"
servlet_api="$output_dir/support/jakarta.servlet-api-6.0.0.jar"

cd "$output_dir"
if ! mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy \
  -Dartifact=jakarta.servlet:jakarta.servlet-api:6.0.0:jar \
  -DoutputDirectory="$output_dir/support" >/dev/null 2>&1 || [[ ! -s "$servlet_api" ]]; then
  echo "Client SDK artifact preparation failed: could not obtain the Jakarta Servlet API JAR" >&2
  exit 1
fi

jq -ce --arg servletApi "$servlet_api" '. + {servletApi: $servletApi}' <<< "$metadata"
