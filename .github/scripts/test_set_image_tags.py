"""Tests of set_image_tags.py.  python -m unittest discover -s .github/scripts -p "test_*.py" """
import unittest
from pathlib import Path

import yaml

import set_image_tags as tags

ROOT = Path(__file__).resolve().parents[2]
OVERLAY = ROOT / "infra/gitops/apps/tiko/overlays/prod/kustomization.yaml"
SHA = "0123456789abcdef0123456789abcdef01234567"


class SetImageTags(unittest.TestCase):
    def setUp(self):
        self.text = OVERLAY.read_text(encoding="utf-8")

    def tags_of(self, text):
        return {i["name"]: i["newTag"] for i in yaml.safe_load(text)["images"]}

    def test_the_overlay_lists_the_ten_images_of_ecr(self):
        self.assertEqual(sorted(tags.images(self.text)), sorted([
            "api-gateway", "appointment-service", "estimation-service", "frontend", "notification-service",
            "onboarding-service", "organization-service", "queue-service", "ticket-service", "user-service"]))

    def test_only_the_named_images_change(self):
        before = self.tags_of(self.text)
        after = self.tags_of(tags.set_tags(self.text, SHA, ["queue-service", "frontend"]))
        self.assertEqual(after["tiko/queue-service"], SHA)
        self.assertEqual(after["tiko/frontend"], SHA)
        for name in before:
            if name not in ("tiko/queue-service", "tiko/frontend"):
                self.assertEqual(after[name], before[name], name)

    def test_only_newtag_lines_change(self):
        updated = tags.set_tags(self.text, SHA, tags.images(self.text))
        changed = [(a, b) for a, b in zip(self.text.splitlines(), updated.splitlines()) if a != b]
        self.assertEqual(len(updated.splitlines()), len(self.text.splitlines()))
        self.assertEqual(len(changed), 10)
        self.assertTrue(all(b.strip() == f"newTag: {SHA}" for _, b in changed))

    def test_the_registry_address_is_never_written(self):
        updated = tags.set_tags(self.text, SHA, tags.images(self.text))
        self.assertNotIn("dkr.ecr", updated)
        self.assertNotIn("newName", updated)

    def test_crlf_files_keep_their_line_endings(self):
        crlf = self.text.replace("\r\n", "\n").replace("\n", "\r\n")
        updated = tags.set_tags(crlf, SHA, ["frontend"])
        self.assertEqual(updated.count("\r\n"), crlf.count("\r\n"))
        self.assertNotIn("\r\r", updated)

    def test_unknown_image_is_refused(self):
        with self.assertRaisesRegex(ValueError, "eureka-server"):
            tags.set_tags(self.text, SHA, ["eureka-server"])

    def test_short_or_mutable_tags_are_refused(self):
        for bad in ("latest", SHA[:7], SHA.upper(), SHA + "0", "dev-" + SHA):
            with self.assertRaises(ValueError, msg=bad):
                tags.set_tags(self.text, bad, ["frontend"])


if __name__ == "__main__":
    unittest.main()
