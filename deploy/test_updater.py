"""Exercise real Git fetch/fast-forward against a disposable local upstream, with Docker mocked."""
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import updater


class UpdateTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        remote = Path(folder.name) / "remote"
        root = Path(folder.name) / "deployment"
        box = root / ".gallery-update"
        for key, value in [("ROOT", root), ("REMOTE", str(remote)), ("BOX", box)]:
            change = patch.object(updater, key, value)
            change.start()
            self.addCleanup(change.stop)

        def git(*args):
            return subprocess.check_output(["git", "-C", remote, *args], text=True).strip()

        remote.mkdir()
        git("init", "-q", "-b", "main")
        git("config", "user.name", "Test")
        git("config", "user.email", "test@example.org")
        (remote / ".gitignore").write_text(".gallery-update/\n.env\n")
        self.history = []
        for version in ("one", "two", "three"):
            (remote / "version").write_text(version)
            git("add", ".")
            git("commit", "-qm", version)
            self.history.append(git("rev-parse", "HEAD"))
            if version == "one":
                git("clone", "-q", str(remote), str(root))
        box.mkdir()
        (root / ".env").write_text("local")
        self.commands = []
        real = updater.run

        def run(*args, **kwargs):
            if args[0] == "git":
                return real(*args, **kwargs)
            if args[1] == "inspect":
                return json.dumps({"com.docker.compose.project": "gallery",
                                   "com.docker.compose.project.config_files": ",".join(str(root / f) for f in
                                              ("docker-compose.yml", "docker-compose.mount.yml", "docker-compose.site.yml"))})
            if "port" in args:
                port = {"8081": "8083", "8082": "8084"}.get(args[-1], args[-1])
                return "0.0.0.0:" + port
            self.commands.append(args)
            if self.build_failure and "build" in args:
                raise subprocess.CalledProcessError(1, args)
            return ""

        self.build_failure = False
        runner = patch.object(updater, "run", run)
        runner.start()
        self.addCleanup(runner.stop)
        health = patch.object(updater, "ready")
        self.health = health.start()
        self.addCleanup(health.stop)

    def submit(self, sha):
        updater.write("request.json", {"sha": sha})
        updater.process()
        self.assertFalse((updater.BOX / "request.json").exists())
        return json.loads((updater.BOX / "state.json").read_text(encoding="utf-8"))

    def test_health_checks_use_deployed_port_mappings(self):
        command = updater.compose_command()
        self.assertIn("docker-compose.site.yml", command)
        self.assertEqual([(8001, False), (8003, False), (8083, False), (8084, False), (8002, True)],
                         updater.published_ports(command))

    def test_pins_selection_preserves_mounts_and_rejects_downgrade(self):
        self.assertEqual("success", self.submit(self.history[1])["stage"])
        self.assertEqual("two", (updater.ROOT / "version").read_text())
        self.assertEqual("local", (updater.ROOT / ".env").read_text())
        self.assertTrue(all("docker-compose.mount.yml" in args for args in self.commands))
        self.assertIn("build", self.commands[1])
        self.assertIn("pixiv-worker", self.commands[2])
        self.assertIn("main-pixiv", self.commands[3])
        self.assertIn("frontend", self.commands[4])
        self.health.assert_called_once()
        self.assertRaises(updater.UpdateError, updater.install, self.history[0])

    def test_rejects_untrusted_input_and_local_edits(self):
        self.assertRaises(updater.UpdateError, updater.install, "main")
        self.assertRaises(updater.UpdateError, updater.install, "0" * 40)
        (updater.ROOT / "version").write_text("local work")
        self.assertRaises(updater.UpdateError, updater.install, self.history[2])
        self.assertEqual("local work", (updater.ROOT / "version").read_text())
        self.assertFalse(self.commands)

    def test_no_restart_after_failed_build_and_same_revision_can_retry(self):
        self.build_failure = True
        self.assertEqual("failed", self.submit(self.history[2])["stage"])
        self.assertFalse(any("up" in args for args in self.commands))
        self.build_failure = False
        self.assertEqual("success", self.submit(self.history[2])["stage"])


if __name__ == "__main__":
    unittest.main()
