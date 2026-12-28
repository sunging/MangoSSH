"""Exercise both the build helper and the isolated publish step without GitHub."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest

from release_highlights import highlights

ROOT = Path(__file__).resolve().parents[1]


class ReleaseHighlightsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.en = self.root / "en-US/changelogs/1.txt"
        self.zh = self.root / "zh-CN/changelogs/1.txt"
        for path in (self.en, self.zh):
            path.parent.mkdir(parents=True)
        self.en.write_bytes(b"One\r\n  line.\r\n \r\nTwo.\r\n")
        self.zh.write_text("一。\n\n二。", encoding="utf-8")
        (self.root / "unsigned").mkdir()

    def test_paragraphs(self):
        self.assertEqual(
            "## What's new\n\n- One line.\n- Two.\n\n## 更新要点\n\n- 一。\n- 二。\n\n---\n\n",
            highlights(self.root, 1),
        )

    def test_missing_or_blank_translation(self):
        self.zh.write_text(" \n\t", encoding="utf-8")
        with self.assertRaises(ValueError):
            highlights(self.root, 1)
        with self.assertRaises(FileNotFoundError):
            highlights(self.root, 2)

    def test_limit_counts_utf16_units(self):
        self.en.write_text("x", encoding="utf-8")
        padding = "x" * (8_000 - len(highlights(self.root, 1)))
        self.en.write_text(padding + "x", encoding="utf-8")
        self.assertEqual(8_000, len(highlights(self.root, 1)))
        self.en.write_text(padding + "🥭", encoding="utf-8")
        with self.assertRaises(ValueError):
            highlights(self.root, 1)

    def merge(self, header, body, *, tag="v0.11.0", draft=True):
        # Run the exact trusted Python block from the checkout-free signing job.
        workflow = (ROOT / ".github/workflows/android-release.yml").read_text(encoding="utf-8")
        script = workflow.split("python3 -I - <<'PY'\n", 1)[1].split("\n          PY\n", 1)[0]
        (self.root / "unsigned/highlights.md").write_bytes(header.encode("utf-8"))
        release = {"body": body, "isDraft": draft, "tagName": tag}
        (self.root / "draft.json").write_text(json.dumps(release), encoding="utf-8")
        subprocess.run(
            [sys.executable, "-I", "-"], cwd=self.root, env=dict(os.environ, RELEASE_TAG="v0.11.0"),
            input=textwrap.dedent(script).encode("utf-8"), check=True, capture_output=True,
        )
        return (self.root / "notes.md").read_bytes().decode("utf-8")

    def test_v0110_retry_preserves_release_please_body(self):
        header = highlights(ROOT / "fastlane/metadata/android", 11000)
        self.assertEqual(10, header.count("\n- "))
        body = "## [0.11.0](url)\r\n\r\n### Features\r\n\r\n* **fix:** x  \r\n---\r\n  "
        first = self.merge(header, body)
        self.assertEqual(header + body, first)
        self.assertEqual(first, self.merge(header, first))
        updated = highlights(self.root, 1)
        self.assertEqual(updated + body, self.merge(updated, header.replace("\n", "\r\n") + body))

    def test_null_body_is_empty_but_unexpected_content_is_rejected(self):
        header = highlights(self.root, 1)
        self.assertEqual(header, self.merge(header, None))
        with self.assertRaises(subprocess.CalledProcessError):
            self.merge(header, [])

    def test_refuses_published_release_wrong_tag_or_broken_header(self):
        header = highlights(self.root, 1)
        with self.assertRaises(subprocess.CalledProcessError):
            self.merge(header, "", draft=False)
        with self.assertRaises(subprocess.CalledProcessError):
            self.merge(header, "", tag="v0.10.0")
        with self.assertRaises(subprocess.CalledProcessError):
            self.merge("## What's new\n", "")


if __name__ == "__main__":
    unittest.main()
