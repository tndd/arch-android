import unittest

from instrumentation import verify_log, verify_xml

ID = "ai.muse.archproto.Journey#works"
EVENT = """INSTRUMENTATION_STATUS: class=ai.muse.archproto.Journey
INSTRUMENTATION_STATUS: test=works
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS_CODE: """
LOG = EVENT + "1\n" + EVENT + "0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
XML = """<testsuite tests="1" skipped="0" failures="0">
<testcase classname="ai.muse.archproto.Journey" name="works"/></testsuite>"""


class RunnerTests(unittest.TestCase):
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
