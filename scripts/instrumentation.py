"""Validate AndroidJUnitRunner's raw event stream against JUnit and the reviewed test inventory."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


CORE = "@core"


def matching(inventory: list[str], patterns: list[str], core: list[str] = []) -> list[str]:
    """名前のどれかを含むテストを台帳の順で返す。指定が無ければ全件。

    @core は開発の途中に流す一覧を指し、ほかの指定と並べられる。
    """
    chosen = set()
    if CORE in patterns:
        if not core or set(core) - set(inventory):
            raise ValueError(f"core list is empty or has unknown tests: {sorted(set(core) - set(inventory))}")
        chosen = set(core)
        patterns = [pattern for pattern in patterns if pattern != CORE]
    unmatched = [pattern for pattern in patterns
                 if not any(pattern in test_id for test_id in inventory)]
    if unmatched:
        raise ValueError(f"no test matches: {' '.join(unmatched)}")
    return [test_id for test_id in inventory
            if (not patterns and not chosen) or test_id in chosen
            or any(pattern in test_id for pattern in patterns)]


def select_shard(inventory: list[str], index: int, count: int) -> list[str]:
    if (not 1 <= count <= len(inventory) or not 0 <= index < count
            or len(inventory) != len(set(inventory))):
        raise ValueError("invalid shard or inventory")
    return inventory[index::count]


def verify_log(log: str, expected: list[str]) -> None:
    count = len(expected)
    if not count or count != len(set(expected)):
        raise ValueError("empty or duplicate inventory")
    fields = {}
    started, finished = [], []
    summary, result = [], []
    for line in log.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if key in fields:
                raise ValueError(f"duplicate field {key}")
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            status = line.split()[-1]
            # sendStatus(100) is reserved for stream-only diagnostics.
            if status == "100" and set(fields) == {"stream"}:
                fields.clear()
                continue
            if status not in ("1", "0") or fields.get("numtests") != str(count):
                raise ValueError(f"failure, skip or unexpected count: {status} {fields}")
            identity = f"{fields.get('class')}#{fields.get('test')}"
            if status == "1" and len(started) == len(finished):
                started.append(identity)
            elif status == "0" and len(started) == len(finished) + 1 and started[-1] == identity:
                finished.append(identity)
            else:
                raise ValueError(f"unpaired events: {identity}")
            fields.clear()
        elif line.startswith("INSTRUMENTATION_CODE:"):
            result.append(line)
        elif line.startswith("OK ("):
            summary.append(line)
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED", "FAILURES!!!",
                              "INSTRUMENTATION_RESULT: shortMsg=")):
            raise ValueError(line)
    if fields or sorted(finished) != sorted(expected) or started != finished:
        raise ValueError(f"test IDs differ: expected {expected}, started {started}, finished {finished}")
    if result != ["INSTRUMENTATION_CODE: -1"] or summary != [f"OK ({count} test{'s' if count != 1 else ''})"]:
        raise ValueError(f"bad instrumentation result {result} {summary}")


def verify_xml(xml: str, expected: str) -> None:
    root = ET.fromstring(xml)
    cases = root.findall("testcase")
    if (root.tag != "testsuite" or root.get("tests") != "1" or root.get("failures") != "0"
            or root.get("skipped") != "0" or root.get("errors", "0") != "0"
            or len(cases) != 1 or len(cases[0])
            or f"{cases[0].get('classname')}#{cases[0].get('name')}" != expected):
        raise ValueError(f"unexpected JUnit result for {expected}: {xml}")


def verify_shards(reports: Path, inventory: list[str], count: int) -> None:
    select_shard(inventory, 0, count)
    expected_dirs = {f"gesture-test-reports-{index}" for index in range(count)}
    if {path.name for path in reports.iterdir()} != expected_dirs:
        raise ValueError("missing or unexpected shard reports")
    for index in range(count):
        directory = reports / f"gesture-test-reports-{index}"
        verify_log((directory / "discovery.log").read_text(), inventory)
        ids = select_shard(inventory, index, count)
        expected_files = {"discovery.log"}
        for position, test_id in enumerate(ids, 1):
            prefix = f"t{position}_{test_id.rsplit('.', 1)[-1]}"
            log, xml = f"{prefix}.log", f"{prefix}.xml"
            expected_files.update((log, xml))
            verify_log((directory / log).read_text(), [test_id])
            verify_xml((directory / xml).read_text(), test_id)
        actual_files = {path.name for path in directory.iterdir() if path.suffix in (".log", ".xml")}
        if actual_files != expected_files:
            raise ValueError(f"unexpected test reports in shard {index}")
        print(f"Shard {index + 1}/{count}: {len(ids)} verified tests")
    print(f"ALL {len(inventory)} INSTRUMENTATION TESTS VERIFIED ACROSS {count} SHARDS")


if __name__ == "__main__":
    inventory = Path(__file__).with_name("instrumentation.txt").read_text().splitlines()
    if any(not re.fullmatch(r"ai\.muse\.archproto\.\w+#\w+", name) for name in inventory):
        raise ValueError("invalid test ID")
    core = Path(__file__).with_name("instrumentation-core.txt").read_text().splitlines()
    if len(sys.argv) >= 4 and sys.argv[1] == "--shard":
        selected = matching(inventory, sys.argv[4:], core)
        print("\n".join(select_shard(selected, int(sys.argv[2]), int(sys.argv[3]))))
    elif len(sys.argv) >= 2 and sys.argv[1] == "--count":
        print(len(matching(inventory, sys.argv[2:], core)))
    elif len(sys.argv) == 4 and sys.argv[1] == "--verify-shards":
        verify_shards(Path(sys.argv[2]), inventory, int(sys.argv[3]))
    elif len(sys.argv) == 2:
        verify_log(Path(sys.argv[1]).read_text(), inventory)
    else:
        _, log_file, xml_file, test_id = sys.argv
        if test_id not in inventory:
            raise ValueError(f"unknown test {test_id}")
        verify_log(Path(log_file).read_text(), [test_id])
        verify_xml(Path(xml_file).read_text(), test_id)
