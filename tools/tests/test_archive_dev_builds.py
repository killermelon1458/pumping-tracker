import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from archive_dev_builds import INDEX, PRIMARY_APP, check_syncthing, refresh


class ArchiveDevBuildsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.active = self.root / "active"
        self.archive = self.root / "archive"
        self.active.mkdir()

    def build(self, code, root=None):
        version = f"1.6.{code}-dev"
        directory = (root or self.active) / version
        directory.mkdir(parents=True)
        stem = f"Pumping-{version}"
        apk = directory / f"{stem}.apk"
        apk.write_bytes(f"synthetic APK {code}".encode())
        data = dict(application_id=PRIMARY_APP, version_name=version, version_code=code,
                    source_head="a" * 40, working_tree_dirty=False,
                    apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
        (directory / f"{stem}.build.json").write_text(json.dumps(data))
        (directory / "BUILD_INFO.md").write_text("Verified synthetic fixture")
        return directory

    def test_rotates_only_completed_unprotected_builds(self):
        directories = [self.build(code) for code in range(1, 7)]
        unfinished = self.active / "1.6.100-dev"
        unfinished.mkdir()
        evidence = directories[1] / "evidence"
        evidence.mkdir()
        (evidence / "summary").write_text("synthetic verification")
        refresh(self.active, self.archive, protected={directories[0].name}, apply=True)
        for directory in [directories[0], unfinished, *directories[3:]]:
            self.assertTrue(directory.exists())
        for directory in directories[1:3]:
            self.assertFalse(directory.exists())
        self.assertEqual("synthetic verification",
                         (self.archive / evidence.relative_to(self.active) / "summary").read_text())
        history = json.loads((self.active / INDEX).read_text())
        self.assertEqual("archived", history["1.6.2-dev"]["location"])
        self.assertEqual("a" * 40, history["1.6.2-dev"]["source_commit"])

    def test_refuses_to_remove_original_when_archived_evidence_differs(self):
        old = self.build(1)
        for code in (2, 3, 4):
            self.build(code)
        stored = self.build(1, self.archive)
        (stored / "BUILD_INFO.md").write_text("Different evidence")
        with self.assertRaises(ValueError):
            refresh(self.active, self.archive, apply=True)
        self.assertTrue(old.exists())
        self.assertEqual("Different evidence", (stored / "BUILD_INFO.md").read_text())

    def test_refuses_syncthing_archive(self):
        config = self.root / "config.xml"
        config.write_text(f'<configuration><folder path="{self.root}"/></configuration>')
        with self.assertRaises(ValueError):
            check_syncthing(self.archive, [config])
        with self.assertRaises(ValueError):
            check_syncthing(self.archive, [])
