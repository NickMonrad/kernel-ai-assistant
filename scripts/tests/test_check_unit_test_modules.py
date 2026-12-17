import contextlib
import io
import pathlib
import tempfile
import unittest

from scripts import check_unit_test_modules as check

SETTINGS = 'include(":app")\ninclude(":core:datetime")\ninclude(":core:ui")\ninclude(":feature:convert")\n'


class CheckUnitTestModulesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        for path in ["app/src/test", "core/datetime/src/test", "core/ui/src/main"]:
            (self.root / path).mkdir(parents=True)

    def tearDown(self):
        self.tmp.cleanup()

    def test_only_included_modules_with_src_test_count(self):
        found = check.modules_with_unit_tests(self.root, SETTINGS)
        self.assertEqual([":app", ":core:datetime"], found)

    def test_module_missing_from_workflow_is_reported(self):
        workflow = "./gradlew :app:testDebugUnitTest"
        self.assertEqual([":core:datetime"], check.missing_from_workflow([":app", ":core:datetime"], workflow))

    def test_module_name_is_not_matched_as_a_prefix(self):
        workflow = "./gradlew :core:datetime:testDebugUnitTest"
        self.assertEqual([":app"], check.missing_from_workflow([":app", ":core:datetime"], workflow))

    def test_main_fails_on_missing_module_and_passes_when_listed(self):
        (self.root / "settings.gradle.kts").write_text(SETTINGS, encoding="utf-8")
        wf = self.root / "ci.yml"
        wf.write_text("./gradlew :app:testDebugUnitTest", encoding="utf-8")
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, check.main(["--root", str(self.root), "--workflow", str(wf)]))
            wf.write_text("./gradlew :app:testDebugUnitTest :core:datetime:testDebugUnitTest", encoding="utf-8")
            self.assertEqual(0, check.main(["--root", str(self.root), "--workflow", str(wf)]))


if __name__ == "__main__":
    unittest.main()
