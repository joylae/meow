from __future__ import annotations

import sys
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from meowbot.images import ImageStore, context_image_relevant  # noqa: E402

PNG = b"\x89PNG\r\n\x1a\n" + b"0" * 64


class ImageStoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.src = self.root / "src.png"
        self.src.write_bytes(PNG)
        self.store = ImageStore(self.root / "images.sqlite3", self.root / "images")
        self.addCleanup(self.store.close)

    def _att(self, name="a.png"):
        return {
            "content_type": "image/png",
            "local_path": str(self.src),
            "size": len(PNG),
            "filename": name,
        }

    def test_capture_and_recent_group_shared(self):
        self.assertEqual(self.store.capture("g1", "m1", "userA", [self._att()]), 1)
        self.assertEqual(self.store.capture("g1", "m1", "userA", [self._att()]), 0)
        items = self.store.recent("g1", since=time.time() - 60)
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["author"], "userA")
        self.assertTrue(Path(items[0]["path"]).exists())
        # 群级缓存：换一个成员提问也能取到同一张图
        got, ambiguous = self.store.context_images("g1", current_author="userB")
        self.assertFalse(ambiguous)
        self.assertEqual(len(got), 1)
        self.assertEqual(got[0]["message_id"], "m1")

    def test_quote_lookup_by_message(self):
        self.store.capture("g1", "m1", "userA", [self._att("x.png")])
        items = self.store.for_message("g1", "m1")
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["filename"], "x.png")

    def test_multiple_images_ambiguous_for_other_user(self):
        self.store.capture("g1", "m1", "userA", [self._att("a.png")])
        self.store.capture("g1", "m2", "userA", [self._att("b.png")])
        got, ambiguous = self.store.context_images("g1", current_author="userB")
        self.assertTrue(ambiguous)
        self.assertEqual(got, [])
        got, ambiguous = self.store.context_images("g1", current_author="userA")
        self.assertFalse(ambiguous)
        self.assertEqual(got[0]["message_id"], "m2")

    def test_24h_prune(self):
        self.store.capture("g1", "m1", "userA", [self._att()])
        with self.store._lock:
            self.store._db.execute(
                "UPDATE images SET ts=?", (time.time() - 25 * 3600,)
            )
            self.store._db.commit()
        self.store.prune()
        self.assertEqual(self.store.recent("g1"), [])
        self.assertEqual(self.store.count(), 0)


class ContextImageRelevanceTest(unittest.TestCase):
    def _judge(self, verdict):
        with mock.patch("meowbot.llm.deployments", return_value=[{"model": "m"}]), \
             mock.patch(
                 "meowbot.media.fetch_image_data_urls",
                 return_value=["data:image/jpeg;base64,AAA"],
             ), \
             mock.patch("meowbot.llm.classify_image_relevance", return_value=verdict):
            return context_image_relevant(
                SimpleNamespace(), "这个报错怎么修", [{"filename": "a.png"}]
            )

    def test_relevant_high_confidence_accepted(self):
        ok, verdict = self._judge(
            {"relevant": True, "confidence": 0.92, "reason": "报错对应", "model": "vision"}
        )
        self.assertTrue(ok)
        self.assertTrue(verdict["accepted"])

    def test_irrelevant_or_low_confidence_rejected(self):
        ok, _ = self._judge({"relevant": False, "confidence": 0.99, "reason": "无关"})
        self.assertFalse(ok)
        ok, verdict = self._judge(
            {"relevant": True, "confidence": 0.55, "reason": "不确定"}
        )
        self.assertFalse(ok)
        self.assertFalse(verdict["accepted"])

    def test_judge_failure_or_missing_model_fails_closed(self):
        ok, verdict = self._judge(None)
        self.assertFalse(ok)
        self.assertEqual(verdict["reason"], "judge_unavailable")
        with mock.patch("meowbot.llm.deployments", return_value=[]):
            ok, verdict = context_image_relevant(
                SimpleNamespace(), "这个报错怎么修", [{"filename": "a.png"}]
            )
        self.assertFalse(ok)
        self.assertEqual(verdict["reason"], "no_model")


if __name__ == "__main__":
    unittest.main()
