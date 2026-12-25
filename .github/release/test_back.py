import contextlib
import io
import json
import os
import tempfile
import unittest
from unittest import mock

import back

TAGS = ["v0.1.0", "v0.1.1", "v0.1.2", "v0.1.3", "nightly", "v0.2", "v0.1.3-beta", "0.1.3"]


class BackTest(unittest.TestCase):
    def test_codes_grow_with_versions(self):
        names = ["0.1.4", "0.1.5", "0.1.10", "0.1.99", "0.2.0", "0.99.99", "1.0.0", "1.0.1", "10.0.0"]
        codes = [back.code(n) for n in names]
        self.assertEqual(sorted(codes), codes)
        self.assertEqual(10400, codes[0])
        self.assertGreater(codes[0], 112)  # 0.1.3 was still numbered by commits
        self.assertLess(back.code("209.99.99"), 2_100_000_000)  # the limit of Android

    def test_way_back_fits_before_the_next_release(self):
        for name, following in [("0.1.4", "0.1.5"), ("0.1.99", "0.2.0"), ("0.99.99", "1.0.0")]:
            for b in back.plan(name, TAGS, lambda v: 8):
                self.assertTrue(back.code(name) < b["code"] < back.code(following))

    def test_two_versions_before_this_one(self):
        got = back.plan("0.1.4", TAGS + ["v0.1.4", "v0.2.0"], lambda v: 8)
        self.assertEqual([("0.1.3", 10401), ("0.1.2", 10402)], [(b["version"], b["code"]) for b in got])
        self.assertEqual(["0.1.10", "0.1.9"], back.earlier("0.2.0", ["v0.1.9", "v0.1.10", "v0.1.2"]))
        self.assertEqual([], back.plan("0.1.0", TAGS, lambda v: 8))

    def test_older_database_gets_no_file(self):
        got = back.plan("0.1.4", TAGS, lambda v: 7 if v == "0.1.2" else 8)
        self.assertEqual([True, False], [b["file"] for b in got])

    def test_bad_names_are_refused(self):
        for bad in ["0.1", "0.1.100", "0.100.1", "v0.1.4", "0.1.4-beta", ""]:
            with self.assertRaises(ValueError):
                back.code(bad)

    def test_database_number_must_be_clear(self):
        line = 'class Db(context: Context) : SQLiteOpenHelper(context, "tv.db", null, 8) {'
        self.assertEqual(8, back.database(line))
        for bad in ["", line + line]:
            with self.assertRaises(ValueError):
                back.database(bad)

    def test_command_writes_the_list_and_names_the_files(self):
        with tempfile.TemporaryDirectory() as d:
            out, printed, warned = os.path.join(d, "back.json"), io.StringIO(), io.StringIO()
            with mock.patch("sys.stdin", io.StringIO("\n".join(TAGS))), mock.patch.object(back, "_database_of", lambda v: 7 if v == "0.1.2" else 8), \
                    contextlib.redirect_stdout(printed), contextlib.redirect_stderr(warned):
                back.main(["0.1.4", "10400", out])
            self.assertEqual("0.1.3 10401\n", printed.getvalue())
            self.assertIn("0.1.2", warned.getvalue())
            with open(out, encoding="utf-8") as f:
                self.assertEqual([{"version": "0.1.3", "code": 10401, "database": 8}, {"version": "0.1.2", "code": 10402, "database": 7}], json.load(f))
            with self.assertRaises(ValueError):
                back.main(["0.1.4", "113", out])


if __name__ == "__main__":
    unittest.main()
