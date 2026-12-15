"""Exercise the SQL strings from LibraryDb.java with a temporary in-memory SQLite database."""
from pathlib import Path
import json
import re
import sqlite3
import unittest

src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/voicetxt/reader"
dao = (src / "LibraryDb.java").read_text(encoding="utf-8")
java_string = r'"(?:[^"\\]|\\.)*"'
queries = {
    method: "".join(json.loads(part) for part in re.findall(java_string, literals))
    for literals, method in re.findall(
        rf'@Query\(\s*({java_string}(?:\s*\+\s*{java_string})*)\s*\)\s*[\w<>]+\s+(\w+)\s*\(',
        dao,
    )
}


class LibraryQueries(unittest.TestCase):
    """Use actual DAO queries. The schema mirrors only the fields under test."""

    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE marks(id INTEGER PRIMARY KEY AUTOINCREMENT, book TEXT, kind TEXT,
                               note TEXT, offset INTEGER, time INTEGER);
            CREATE INDEX book_kind ON marks(book,kind,id);
            CREATE TABLE library(id TEXT PRIMARY KEY, name TEXT, source TEXT, rank INTEGER,
                                 size INTEGER, date INTEGER);
        """)

    def run_dao(self, name, **params):
        return self.db.execute(queries[name], params).fetchall()

    def add(self, book, kind, offset, note=""):
        return self.db.execute(
            "INSERT INTO marks(book,kind,note,offset,time) VALUES(?,?,?,?,?)",
            (book, kind, note, offset, 1000)).lastrowid

    def test_bookmarks_order_notes_and_removal(self):
        initial = self.add("a", "bookmark", 188, "记号 ' 🌙")
        self.add("a", "history", 28)
        self.add("b", "bookmark", 28)
        latest = self.add("a", "bookmark", 488)
        rows = self.run_dao("list", book="a", kind="bookmark")
        self.assertEqual([row[0] for row in rows], [latest, initial])
        self.assertEqual((rows[1][3], rows[1][4]), ("记号 ' 🌙", 188))
        self.run_dao("remove", id=latest)
        self.assertEqual(len(self.run_dao("all", book="a")), 2)
        self.run_dao("erase", book="a")
        self.assertEqual(self.run_dao("all", book="a"), [])
        self.assertEqual(len(self.run_dao("all", book="b")), 1)

    def test_history_trim_is_local_and_preserves_bookmarks(self):
        self.add("a", "bookmark", 1)
        for i in range(141):
            self.add("a", "history", i)
            self.add("b", "history", i)
        self.run_dao("trim", book="a")
        history = self.run_dao("list", book="a", kind="history")
        self.assertEqual([row[4] for row in history], list(range(140, 40, -1)))
        self.assertEqual(len(self.run_dao("list", book="b", kind="history")), 141)
        self.assertEqual(len(self.run_dao("list", book="a", kind="bookmark")), 1)

    def test_rank_and_clear_do_not_touch_progress(self):
        self.add("a", "bookmark", 99)
        self.db.executemany("INSERT INTO library(id, rank) VALUES(?,?)",
                            [("a", 1), ("b", 0), ("c", 2)])
        self.assertEqual([row[0] for row in self.run_dao("books")], ["b", "a", "c"])
        self.run_dao("clearShelf")
        self.assertEqual(self.run_dao("books"), [])
        self.assertEqual(len(self.run_dao("all", book="a")), 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)
