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

"""Exercise the workflow's shell step against a stateful GitHub CLI stub."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ACTIONS_BOT = {"__typename": "Bot", "login": "github-actions"}
CLOSED_AT = "2026-12-10T12:00:00Z"


def mock_gh(args):
    state_file = Path(os.environ["MOCK_STATE"])
    pr = json.loads(state_file.read_text())
    endpoint = "repos/OpenIdentityPlatform/OpenAM/pulls/42"
    if args[:2] == ["api", endpoint]:
        if pr["state"] == "open":
            print(pr["base"])
        return
    if args[:4] == ["api", "--method", "PATCH", endpoint]:
        if args[5] == "state=closed":
            pr["base"] = pr.pop("retarget", pr["base"])
            pr["state"] = "closed"
            closure_actor = pr.pop("manual_closer", None)
            pr["actor"] = closure_actor or ACTIONS_BOT
            pr["closed_at"] = CLOSED_AT
            if args[6:] == ["--jq", ".closed_at // empty"]:
                print(CLOSED_AT)
            else:
                assert args[6:] == ["--silent"], args
        elif args[5] == "state=open":
            pr["state"] = "open"
        else:
            raise AssertionError(f"Unexpected state update {args!r}")
        state_file.write_text(json.dumps(pr))
        return
    if args[:2] == ["api", "graphql"]:
        assert "owner=OpenIdentityPlatform" in args and "repo=OpenAM" in args and "number=42" in args
        assert args[-2:] == ["--jq", ".data.repository.pullRequest"], args
        print(json.dumps({
            "state": pr["state"].upper(),
            "baseRefName": pr["base"],
            "closedAt": pr.get("newer_closure", pr["closed_at"]),
            "timelineItems": {"nodes": [{"actor": pr["actor"]}]},
        }))
        return
    raise AssertionError(f"Unexpected GitHub CLI call {args!r}")


class PRBasePolicyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workflow = Path(__file__).resolve().parents[1] / "workflows" / "pr-base-policy.yml"
        parsed = subprocess.check_output([
            "ruby", "-ryaml", "-rjson", "-e",
            "puts JSON.generate(YAML.safe_load(File.read(ARGV.fetch(0))))", str(workflow),
        ], text=True)
        cls.workflow = json.loads(parsed)
        cls.job = cls.workflow["jobs"]["enforce-pr-base"]
        cls.step = cls.job["steps"][0]

    def enforce(self, base, **race):
        with tempfile.TemporaryDirectory() as directory:
            tmp = Path(directory)
            state_file = tmp / "pr.json"
            state_file.write_text(json.dumps({"base": base, "state": "open", **race}))
            mock = tmp / "gh"
            mock.write_text('#!/bin/sh\nexec "$MOCK_PYTHON" "$MOCK_SCRIPT" --mock-gh "$@"\n')
            mock.chmod(0o755)
            subprocess.run(["bash", "-e", "-o", "pipefail", "-c", self.step["run"]], check=True, env={
                "PATH": f"{tmp}:{os.environ['PATH']}",
                "MOCK_STATE": str(state_file),
                "MOCK_PYTHON": sys.executable,
                "MOCK_SCRIPT": str(Path(__file__).resolve()),
                "GITHUB_REPOSITORY": "OpenIdentityPlatform/OpenAM",
                "PR_NUMBER": "42",
                "ALLOWED_PR_BASES": self.step["env"]["ALLOWED_PR_BASES"],
            })
            return json.loads(state_file.read_text())

    def test_allowed_bases_stay_open(self):
        for base in ("master", "sustaining/15.2.x"):
            with self.subTest(base=base):
                self.assertEqual(self.enforce(base)["state"], "open")

    def test_disallowed_base_closes(self):
        self.assertEqual(self.enforce("master-extra")["state"], "closed")

    def test_retarget_between_read_and_close_stays_open(self):
        for base in ("master", "sustaining/15.2.x"):
            with self.subTest(base=base):
                result = self.enforce("feature/base", retarget=base)
                self.assertEqual((result["base"], result["state"]), (base, "open"))

    def test_concurrent_manual_closure_stays_closed(self):
        closer = {"__typename": "User", "login": "maintainer"}
        result = self.enforce("feature/base", retarget="master", manual_closer=closer)
        self.assertEqual((result["base"], result["state"], result["actor"]), ("master", "closed", closer))

    def test_a_newer_closure_stays_closed(self):
        result = self.enforce("feature/base", retarget="master", newer_closure="2026-12-10T12:00:01Z")
        self.assertEqual(result["state"], "closed")

    def test_reconciliation_can_finish_with_another_event_pending(self):
        self.assertFalse(self.workflow["concurrency"]["cancel-in-progress"])
        self.assertEqual(self.job["timeout-minutes"], 5)


if __name__ == "__main__":
    if sys.argv[1:2] == ["--mock-gh"]:
        mock_gh(sys.argv[2:])
    else:
        unittest.main()
