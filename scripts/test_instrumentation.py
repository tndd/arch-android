from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from instrumentation import matching, select_shard, verify_log, verify_shards, verify_xml

ID = "ai.muse.archproto.Journey#works"
EVENT = """INSTRUMENTATION_STATUS: class=ai.muse.archproto.Journey
INSTRUMENTATION_STATUS: test=works
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS_CODE: """
LOG = EVENT + "1\n" + EVENT + "0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
XML = """<testsuite tests="1" skipped="0" failures="0">
<testcase classname="ai.muse.archproto.Journey" name="works"/></testsuite>"""


class RunnerTests(unittest.TestCase):
    def test_shards_cover_every_id_once(self):
        ids = [f"{ID}{i}" for i in range(38)]
        shards = [select_shard(ids, index, 5) for index in range(5)]
        self.assertEqual([len(shard) for shard in shards], [8, 8, 8, 7, 7])
        self.assertCountEqual([test_id for shard in shards for test_id in shard], ids)
        self.assertEqual(select_shard(ids, 0, 1), ids)

    def test_filter_by_name(self):
        ids = [ID, ID + "Other", "ai.muse.archproto.Else#thing"]
        self.assertEqual(matching(ids, []), ids)
        self.assertEqual(matching(ids, ["Else", "Other"]), ids[1:])
        with self.assertRaises(ValueError):
            matching(ids, ["works", "typo"])

    def test_core_list_can_be_combined_with_names(self):
        ids = [ID, ID + "Other", "ai.muse.archproto.Else#thing"]
        self.assertEqual(matching(ids, ["@core"], [ids[2]]), ids[2:])
        self.assertEqual(matching(ids, ["@core", "Other"], [ids[2]]), ids[1:])
        with self.assertRaises(ValueError):
            matching(ids, ["@core"], ["ai.muse.archproto.Gone#missing"])

    def test_invalid_shard_rejected(self):
        for inventory, index, count in (([ID], 0, 0), ([ID], -1, 1),
                                        ([ID], 1, 1), ([ID], 0, 2), ([ID, ID], 0, 1)):
            with self.subTest(inventory=inventory, index=index, count=count), self.assertRaises(ValueError):
                select_shard(inventory, index, count)

    def test_combined_shard_reports_require_every_expected_test(self):
        ids = [ID, ID + "Other"]
        events = EVENT.replace("numtests=1", "numtests=2")
        discovery = (events + "1\n" + events + "0\n"
                     + events.replace("works", "worksOther") + "1\n"
                     + events.replace("works", "worksOther") + "0\n"
                     + "OK (2 tests)\nINSTRUMENTATION_CODE: -1\n")
        with TemporaryDirectory() as temporary:
            reports = Path(temporary)
            with self.assertRaises(ValueError):
                verify_shards(reports, ids, 0)
            for index, test_id in enumerate(ids):
                directory = reports / f"gesture-test-reports-{index}"
                directory.mkdir()
                (directory / "discovery.log").write_text(discovery)
                name = test_id.split("#")[1]
                prefix = directory / f"t1_Journey#{name}"
                prefix.with_suffix(".log").write_text(LOG.replace("works", name))
                prefix.with_suffix(".xml").write_text(XML.replace("works", name))
            verify_shards(reports, ids, 2)
            (directory / "extra.log").touch()
            with self.assertRaises(ValueError):
                verify_shards(reports, ids, 2)
            (directory / "extra.log").unlink()
            prefix.with_suffix(".xml").write_text(XML)
            with self.assertRaises(ValueError):
                verify_shards(reports, ids, 2)
            prefix.with_suffix(".xml").unlink()
            with self.assertRaises(FileNotFoundError):
                verify_shards(reports, ids, 2)

    def test_exact_id(self):
        verify_log(LOG, [ID])
        verify_xml(XML, ID)

    def test_wrong_missing_or_duplicate_ids(self):
        for ids in ([], [ID, ID], [ID + "Other"], [ID, ID + "Other"]):
            with self.subTest(ids=ids), self.assertRaises(ValueError):
                verify_log(LOG, ids)

    def test_failures_even_with_ok_marker(self):
        for log in ("OK (0 tests)\nINSTRUMENTATION_CODE: -1", LOG + LOG,
                    LOG.replace("numtests=1", "numtests=0"), LOG.replace("CODE: -1", "CODE: 0"),
                    LOG.replace("works", "unknown", 1), LOG.replace("CODE: 0", "CODE: -3"),
                    LOG.replace("CODE: 0", "CODE: -4"), LOG.replace("CODE: 0", "CODE: -2")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                verify_log(log, [ID])

    def test_junit_mismatch_or_skipped(self):
        for xml in (XML.replace("works", "other"), XML.replace('skipped="0"', 'skipped="1"'),
                    XML.replace("/>", "><skipped/></testcase>"), XML.replace('tests="1"', 'tests="0"')):
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                verify_xml(xml, ID)


if __name__ == "__main__":
    unittest.main()
