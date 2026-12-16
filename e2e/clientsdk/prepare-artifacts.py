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

import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import shutil
import sys
import zipfile


def one(matches, label):
    matches = list(matches)
    if len(matches) != 1:
        raise ValueError(f"{label}: expected exactly one artifact, found {len(matches)}")
    return matches[0]


def sha256(stream):
    digest = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        digest.update(block)
    return digest.hexdigest()


def build_metadata(jar, label):
    try:
        manifest = jar.read("META-INF/MANIFEST.MF").decode("utf-8")
    except (KeyError, UnicodeDecodeError):
        raise ValueError(f"{label}: missing or unreadable JAR manifest") from None

    fields = ("Version", "Revision", "Build-Time")
    metadata = {}
    for line in manifest.splitlines():
        if not line:  # Only the main manifest section describes the build.
            break
        name, _, value = line.partition(": ")
        if name in fields:
            if name in metadata:
                raise ValueError(f"{label}: duplicate {name} in JAR manifest")
            metadata[name] = value
    for name in fields:
        if not metadata.get(name, "").strip():
            raise ValueError(f"{label}: missing {name} in JAR manifest")
    return metadata


def server_build(war, version):
    label = "Server WAR openam-core"
    try:
        with zipfile.ZipFile(war) as server:
            core = one((entry for entry in server.infolist()
                        if entry.filename == f"WEB-INF/lib/openam-core-{version}.jar"), label)
            with zipfile.ZipFile(BytesIO(server.read(core))) as jar:
                return build_metadata(jar, label)
    except zipfile.BadZipFile:
        raise ValueError(f"{label}: unreadable WAR or nested JAR") from None


def verify(path, expected_sha256, war=None):
    label = "Current SDK"
    if not path.is_file() or not zipfile.is_zipfile(path):
        raise ValueError(f"{label}: expected a readable JAR")
    with zipfile.ZipFile(path) as jar:
        if "com/sun/identity/authentication/AuthContext.class" not in jar.namelist():
            raise ValueError(f"{label}: JAR does not contain the Client SDK")
        metadata = build_metadata(jar, label)
    version = metadata["Version"]
    if not re.fullmatch(r"[A-Za-z0-9._+-]+", version):
        raise ValueError(f"{label}: invalid SDK version in JAR manifest")
    with path.open("rb") as jar:
        digest = sha256(jar)
    if digest != expected_sha256:
        raise ValueError(f"{label}: SHA-256 does not match the JAR in the distribution ZIP")
    if war is not None:
        if war.stem != f"OpenAM-{version}":
            raise ValueError(f"{label}: manifest version does not match the server WAR")
        server = server_build(war, version)
        for name, value in metadata.items():
            if value != server[name]:
                raise ValueError(f"{label}: {name} does not match openam-core in the server WAR")
    return {"sha256": digest, "version": version}


def prepare(build, output):
    war = one(build.glob("openam-server/target/OpenAM-*.war"), "Server WAR")
    kit = one(build.glob("openam-distribution/openam-distribution-kit/target/OpenAM-*.zip"),
              "Distribution ZIP")

    if kit.stem != war.stem:
        raise ValueError("Distribution ZIP: version does not match the server WAR")
    version = war.stem[len("OpenAM-"):]

    with war.open("rb") as packaged_war:
        war_digest = sha256(packaged_war)
    with zipfile.ZipFile(kit) as distribution:
        packaged_war = one((member for member in distribution.infolist()
                            if member.filename == f"openam/{war.name}"), "WAR in distribution ZIP")
        with distribution.open(packaged_war) as source:
            if sha256(source) != war_digest:
                raise ValueError("Server WAR: SHA-256 does not match the WAR in the distribution ZIP")
        sdk = one((member for member in distribution.infolist()
                   if Path(member.filename).parent == Path("openam")
                   and Path(member.filename).match("ClientSDK-*.jar")), "Current SDK in distribution ZIP")

        if sdk.filename != f"openam/ClientSDK-{version}.jar":
            raise ValueError("Current SDK: filename version does not match the server WAR")
        with distribution.open(sdk) as source:
            expected_current_sha256 = sha256(source)

        output.mkdir(parents=True, exist_ok=True)
        current_jar = output / Path(sdk.filename).name
        with distribution.open(sdk) as source, current_jar.open("wb") as target:
            shutil.copyfileobj(source, target)

    current = verify(current_jar, expected_current_sha256, war)
    return {"current": current, "warSha256": war_digest,
            "currentJar": str(current_jar.resolve())}


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    preparation = commands.add_parser("prepare")
    for argument in ("build", "output"):
        preparation.add_argument(argument, type=Path)
    verification = commands.add_parser("verify")
    verification.add_argument("current", type=Path)
    verification.add_argument("expected_current_sha256")

    args = parser.parse_args()
    try:
        if args.command == "prepare":
            result = prepare(args.build, args.output)
        else:
            result = verify(args.current, args.expected_current_sha256)
    except (OSError, ValueError, zipfile.BadZipFile) as failure:
        sys.exit(f"Client SDK artifact preparation failed: {failure}")
    print(json.dumps(result))


if __name__ == "__main__":
    main()
