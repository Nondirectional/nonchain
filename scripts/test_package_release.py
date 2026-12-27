"""Local distribution checks. Run from the root after mvn -Prelease clean verify."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import runpy
import shutil
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import BadZipFile, ZipFile

release = runpy.run_path(str(Path(__file__).with_name("package-release.py")))
version = release["modules"]["declarations"]()


class DistributionTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def test_release_matches_all_coordinates_and_hashes(self):
        files, moment = release["collect"](version)
        expected = set()
        projects = ["parent", "bom", *release["LIBRARIES"]]
        for module in projects:
            artifact = "nonchain-" + module
            prefix = f"repository/io/github/nondirectional/{artifact}/{version}/{artifact}-{version}"
            expected.add(prefix + ".pom")
            if module not in ("parent", "bom"):
                expected.update(prefix + suffix for suffix in (".jar", "-sources.jar", "-javadoc.jar"))
        self.assertEqual(expected, set(files))
        data = release["bundle"](files, moment)
        self.assertEqual(data, release["bundle"](dict(reversed(files.items())), moment))
        with ZipFile(BytesIO(data)) as archive:
            self.assertCountEqual([*expected, "SHA256SUMS"], archive.namelist())
            hashes = [f"{sha256(archive.read(name)).hexdigest()}  {name}" for name in sorted(expected)]
            self.assertEqual(hashes, archive.read("SHA256SUMS").decode().splitlines())

    def test_snapshot_is_not_a_release(self):
        with self.assertRaisesRegex(SystemExit, "expected a final"):
            release["collect"](version + "-SNAPSHOT")

    def test_retry_preserves_existing_output_and_rejects_changes(self):
        save = release["save"]
        path = save(self.root, version, b"first")
        checksum = path.with_suffix(".zip.sha256")
        self.assertEqual(checksum.read_text(), f"{sha256(b'first').hexdigest()}  {path.name}\n")
        self.assertEqual(path, save(self.root, version, b"first"))
        with self.assertRaisesRegex(SystemExit, "refusing to replace"):
            save(self.root, version, b"changed")
        self.assertEqual(path.read_bytes(), b"first")
        path.unlink()
        with self.assertRaisesRegex(SystemExit, "refusing to replace"):
            save(self.root, version, b"another")
        self.assertFalse(path.exists())

    def test_rejects_stale_pom_classes_sources_and_documentation(self):
        core = Path("nonchain-core")
        folder = self.root / core.name
        shutil.copytree(core, folder)
        for suffix, relative in [
            ("", "pom.xml"),
            ("", "target/classes/io/github/nondirectional/nonchain/core/RunId.class"),
            ("-sources", "src/main/java/io/github/nondirectional/nonchain/core/RunId.java"),
            ("-javadoc", "target/reports/apidocs/io/github/nondirectional/nonchain/core/RunId.html"),
        ]:
            with self.subTest(path=relative):
                source = folder / relative
                jar = folder / "target" / f"nonchain-core-{version}{suffix}.jar"
                original = source.read_bytes()
                source.write_bytes(original + b"changed")
                with self.assertRaisesRegex(SystemExit, "stale"):
                    release["verify_jar"](jar.read_bytes(), folder, version, suffix)
                source.write_bytes(original)

    def test_missing_sources_are_rejected_before_packaging(self):
        missing = Path("nonchain-core/target") / f"nonchain-core-{version}-sources.jar"
        real = Path.is_file
        with patch.object(Path, "is_file", lambda candidate: candidate != missing and real(candidate)):
            with self.assertRaisesRegex(SystemExit, "missing .*sources.jar"):
                release["collect"](version)

    def test_swapped_and_truncated_attachments(self):
        folder = Path("nonchain-core")
        other = Path("nonchain-model/target") / f"nonchain-model-{version}-javadoc.jar"
        with self.assertRaisesRegex(SystemExit, "unexpected JAR contents"):
            release["verify_jar"](other.read_bytes(), folder, version, "-javadoc")
        with self.assertRaises(BadZipFile):
            release["verify_jar"](other.read_bytes()[:200], folder, version, "-javadoc")


if __name__ == "__main__":
    unittest.main()
