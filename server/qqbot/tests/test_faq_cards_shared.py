import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "server" / "qqbot"))

from meowbot import faq_cards


def test_shared_faq_json_exists_and_parses():
    cards_path = ROOT / "client" / "apps" / "web" / "src" / "help" / "faqCards.json"
    cards = json.loads(cards_path.read_text(encoding="utf-8"))
    assert len(cards) >= 15
    ids = [c["id"] for c in cards]
    assert len(ids) == len(set(ids))
    for c in cards:
        assert c["title"] and c["steps"] and c["keywords"] and c["tools"]


def test_search_cards_matches_update_and_plugin():
    hits = faq_cards.search_cards("插件安装失败", limit=3)
    assert hits and any("插件" in c["title"] for c in hits)
    hits = faq_cards.search_cards("检查更新失败", limit=3)
    assert hits and any("更新" in c["title"] for c in hits)
    body, title = faq_cards.format_card(hits[0])
    assert title and "1." in body


def test_web_ai_and_bot_share_same_file():
    assert faq_cards._cards_path().name == "faqCards.json"
    assert "client" in str(faq_cards._cards_path())


def test_container_layout_finds_packaged_faq_cards(monkeypatch, tmp_path):
    fake_module = tmp_path / "meowbot" / "faq_cards.py"
    fake_module.parent.mkdir()
    packaged = tmp_path / "client" / "apps" / "web" / "src" / "help" / "faqCards.json"
    packaged.parent.mkdir(parents=True)
    packaged.write_text(json.dumps([{"id": "x", "title": "t", "steps": ["1"], "keywords": ["k"]}]), encoding="utf-8")
    monkeypatch.delenv("MEOW_FAQ_CARDS", raising=False)
    monkeypatch.setattr(faq_cards, "__file__", str(fake_module))
    assert faq_cards._cards_path() == packaged


def test_flat_container_module_path_does_not_crash(monkeypatch):
    monkeypatch.delenv("MEOW_FAQ_CARDS", raising=False)
    monkeypatch.setattr(faq_cards, "__file__", "/meowbot/faq_cards.py")
    assert faq_cards._cards_path().name == "faqCards.json"