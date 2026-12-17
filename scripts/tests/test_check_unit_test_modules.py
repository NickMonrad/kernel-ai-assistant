import contextlib
import io
import pathlib
import shutil
import tempfile
import unittest

from scripts import check_unit_test_modules as check

SETTINGS = 'include(":app")\ninclude(":core:datetime")\ninclude(":core:ui")\ninclude(":feature:convert")\n'
WORKFLOW_OK = """jobs:
  unit-tests:
    steps:
      - name: Unit tests
        run: ./gradlew --continue :app:testDebugUnitTest :core:datetime:testDebugUnitTest
      - name: Other
        run: echo :core:datetime:testDebugUnitTest
"""


class CheckUnitTestModulesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        for path in ["app/src/test", "core/datetime/src/test", "core/ui/src/main"]:
            (self.root / path).mkdir(parents=True)

    def tearDown(self):
        self.tmp.cleanup()

    def run_main(self, workflow_text):
        (self.root / "settings.gradle.kts").write_text(SETTINGS, encoding="utf-8")
        wf = self.root / "ci.yml"
        wf.write_text(workflow_text, encoding="utf-8")
        with contextlib.redirect_stdout(io.StringIO()) as out:
            code = check.main(["--root", str(self.root), "--workflow", str(wf)])
        return code, out.getvalue()

    def test_only_included_modules_with_src_test_count(self):
        self.assertEqual([":app", ":core:datetime"], check.modules_with_unit_tests(self.root, SETTINGS))

    def test_missing_module_is_reported_and_prefix_is_not_a_match(self):
        self.assertEqual([":core:datetime"], check.missing_from_workflow([":core:datetime"], ":core:datetime_x:testDebugUnitTest"))
        self.assertEqual([":app"], check.missing_from_workflow([":app", ":core:datetime"], "./gradlew :core:datetime:testDebugUnitTest"))

    def test_only_the_unit_tests_step_counts(self):
        # :core:datetime appears only in another step's run line, so it is missing from the Unit tests step.
        wf = WORKFLOW_OK.replace("--continue :app:testDebugUnitTest :core:datetime:testDebugUnitTest", "--continue :app:testDebugUnitTest")
        code, out = self.run_main(wf)
        self.assertEqual(1, code)
        self.assertIn(":core:datetime", out)

    def test_passes_when_every_module_is_listed(self):
        code, _ = self.run_main(WORKFLOW_OK)
        self.assertEqual(0, code)

    def test_fails_when_the_unit_tests_step_is_missing(self):
        code, out = self.run_main("jobs:\n  x:\n    steps:\n      - name: Lint\n        run: ./gradlew lint\n")
        self.assertEqual(1, code)
        self.assertIn("cannot check", out)

    def test_fails_when_no_module_is_found(self):
        shutil.rmtree(self.root / "app")
        shutil.rmtree(self.root / "core" / "datetime")
        code, out = self.run_main(WORKFLOW_OK)
        self.assertEqual(1, code)
        self.assertIn("no Gradle module", out)


if __name__ == "__main__":
    unittest.main()
