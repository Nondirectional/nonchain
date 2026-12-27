"""Regression tests for inherited Maven settings. Run from the repository root."""
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

declarations = runpy.run_path(str(Path(__file__).with_name("verify-modules.py")))["declarations"]


class DeclarationTest(unittest.TestCase):
    def reject_change(self, module, old, new, reason):
        target = Path(module) / "pom.xml"
        source = target.read_text(encoding="utf-8")
        self.assertEqual(source.count(old), 1)
        modified = ET.ElementTree(ET.fromstring(source.replace(old, new)))
        parse = ET.parse
        with patch.object(ET, "parse", lambda p: modified if p == target else parse(p)):
            with self.assertRaisesRegex(SystemExit, reason):
                declarations()

    def test_actual_reactor(self):
        self.assertTrue(declarations())

    def test_bom_inherits_managed_entries(self):
        self.reject_change("nonchain-parent", "</modules>", """</modules>
          <dependencyManagement><dependencies><dependency>
            <groupId>io.github.nondirectional.examples</groupId>
            <artifactId>model-only</artifactId><version>1.0</version>
          </dependency></dependencies></dependencyManagement>""", "nonchain-parent: inheritance")

    def test_missing_quickstart(self):
        self.reject_change("examples/quickstarts", "<module>workflow</module>", "", "quickstart modules")

    def test_child_overrides_inherited_skip(self):
        self.reject_change("examples/quickstarts/model", "<properties>",
                           "<properties><maven.install.skip>false</maven.install.skip>",
                           "quickstart-model: example must not publish")

    def test_plugin_overrides_skip_property(self):
        self.reject_change("examples/model-only", "<plugins>", """<plugins>
          <plugin><artifactId>maven-install-plugin</artifactId>
            <configuration><skip>false</skip></configuration></plugin>""",
                           "model-only: use only project properties")


if __name__ == "__main__":
    unittest.main()
