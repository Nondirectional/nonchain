"""Exercise both integration-test launchers with local command doubles, without a Docker daemon."""
import os
from pathlib import Path
import socket
import subprocess
from tempfile import TemporaryDirectory
import unittest

JDBC = "integrations/nonchain-jdbc/test-jdbc.sh"
SEARCH = "integrations/nonchain-elasticsearch/test-elasticsearch.sh"
ROOT = Path(__file__).resolve().parents[1]

# Never log passwords, environment variables or Maven options.
DOUBLE = r"""#!/usr/bin/env bash
set -eu
name=$(basename "$0")
if [[ $name == docker && $1 == context ]]; then
    echo "$TEST_ENDPOINT"
    exit 0
fi
if [[ $name != docker ]]; then
    echo "$name" >> "$CALLS"
    if [[ $name == mvn ]]; then exit "$RESULT"; fi
    exit 0
fi
echo "$1" >> "$CALLS"
[[ -z ${DOCKER_CONTEXT:-} && $DOCKER_HOST == "$LOCAL" ]] || exit 7
case "$1" in
  run)
    [[ " $* " == *" --rm "* && " $* " == *" --pull=never "* ]]
    while [[ $1 != --cidfile ]]; do shift; done
    if [[ $2 == */postgres_id.cid && $RESULT == 8 ]]; then exit 8; fi
    printf '%064d' "$(grep -c '^run$' "$CALLS")" > "$2"
    if [[ $RESULT == 10 ]]; then exit 10; fi
    if [[ $RESULT == 11 ]]; then echo "invalid" > "$2"; fi
    cat "$2"
    ;;
  port) echo "$ADDRESS" ;;
  stop) [[ $2 =~ ^0{63}[12]$ ]] || exit 9; echo "$2" >> "$CALLS" ;;
  exec) exit 0 ;;
  *) exit 7 ;;
esac
"""


class LocalDockerTest(unittest.TestCase):
    def run_script(self, script, *, host=None, endpoint=None, address="127.0.0.1:32656", result=0):
        with TemporaryDirectory() as tmp, socket.socket(socket.AF_UNIX) as sock:
            path = Path(tmp)
            sock.bind(str(path / "daemon.sock"))
            local = "unix://" + str(path / "daemon.sock")
            calls = path / "calls"
            calls.touch()
            for command in ("docker", "curl", "mvn"):
                file = path / command
                file.write_text(DOUBLE)
                file.chmod(0o700)
            env = dict(PATH=tmp + os.pathsep + os.defpath, TMPDIR=tmp, LOCAL=local, CALLS=str(calls),
                       TEST_ENDPOINT=endpoint or local, ADDRESS=address, RESULT=str(result))
            if host:
                env["DOCKER_HOST"] = host
            if endpoint:
                env["DOCKER_CONTEXT"] = "test"
            run = subprocess.run(["bash", script, "-o"], cwd=ROOT, env=env, timeout=10, capture_output=True)
            self.assertFalse(any(p.is_dir() for p in path.iterdir()), "temporary directory not cleaned up")
            return run.returncode, calls.read_text().splitlines()

    def test_remote_or_missing_socket_fails_before_creating_anything(self):
        for script in (JDBC, SEARCH):
            for opts in (dict(host="tcp://example.invalid:1234"), dict(endpoint="ssh://example.invalid"),
                         dict(host="unix:///nonexistent-nonchain.sock")):
                with self.subTest(script=script, options=opts):
                    status, calls = self.run_script(script, **opts)
                    self.assertNotEqual(status, 0)
                    self.assertEqual(calls, [])

    def test_invalid_bindings_stop_before_clients(self):
        for script, count in ((JDBC, 2), (SEARCH, 1)):
            for address in ("0.0.0.0:32656", "127.0.0.1:0", "127.0.0.1:65536"):
                with self.subTest(script=script, address=address):
                    status, calls = self.run_script(script, address=address)
                    self.assertNotEqual(status, 0)
                    self.assertNotIn("mvn", calls)
                    self.assertNotIn("curl", calls)
                    self.assertEqual(calls.count("stop"), count)

    def test_success_and_maven_failure_clean_up_only_created_containers(self):
        for script, count in ((JDBC, 2), (SEARCH, 1)):
            for code in (0, 4):
                with self.subTest(script=script, code=code):
                    status, calls = self.run_script(script, result=code)
                    self.assertEqual(status, code)
                    self.assertEqual(calls.count("mvn"), 1 if code else count)
                    self.assertEqual([s for s in calls if s.isdecimal()], [f"{i:064d}" for i in range(1, count + 1)])

    def test_second_start_failure_still_stops_first_database(self):
        status, calls = self.run_script(JDBC, result=8)
        self.assertEqual(status, 8)
        self.assertEqual(calls, ["run", "run", "stop", f"{1:064d}"])

    def test_failed_start_with_container_id_is_recoverable(self):
        for script in (JDBC, SEARCH):
            status, calls = self.run_script(script, result=10)
            self.assertEqual(status, 10)
            self.assertEqual(calls, ["run", "stop", f"{1:064d}"])

    def test_invalid_ids_are_never_used_for_cleanup(self):
        for script in (JDBC, SEARCH):
            status, calls = self.run_script(script, result=11)
            self.assertNotEqual(status, 0)
            self.assertEqual(calls, ["run"])


if __name__ == "__main__":
    unittest.main()
