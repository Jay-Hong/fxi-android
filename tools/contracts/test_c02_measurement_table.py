"""Pure-stdlib tests of c02_measurement_table: 통과 only for a complete run in budget with its evidence."""
import hashlib
import json
import os
import tempfile
import unittest
from xml.sax.saxutils import escape

import c02_measurement_table as t
import test_c02_w09_evidence as w09

CLS = "com.jay.fxi.budget.PremiumGraphCutoverAcceptanceTest"
IN = "Verdict(apiExcessMilli=9000, wsExcessMilli=0, apiInFlight=3, refused=[], answered429=0, apiInFlightHeaders=3, apiInFlightBodies=3)"
OVER = "Verdict(apiExcessMilli=10023, wsExcessMilli=0, apiInFlight=3, refused=[], answered429=0, apiInFlightHeaders=3, apiInFlightBodies=3)"
ROWS = ["C02M-L1a five", "C02M-L1b order", "C02M-A05t1600 timed"]


def out(label, verdict=IN, timeline=True, extra=""):
    lines = []
    if timeline:
        lines.append(f"CUT-C02 {label} timeline: 1ms api /api/entitlements -> 200 body@2ms")
    if verdict:
        lines.append(f"CUT-C02 {label} verdict: {verdict}")
    if extra:
        lines.append(extra)
    return "\n".join(lines)


class C02MeasurementTableTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.cases = os.path.join(self.dir.name, "cases.json")
        self.results = os.path.join(self.dir.name, "results")
        os.makedirs(self.results)
        with open(self.cases, "w", encoding="utf-8") as f:
            json.dump({"class": CLS, "cases": ROWS}, f)

    def tearDown(self):
        self.dir.cleanup()

    def write(self, cases, name="TEST-run.xml"):
        body = ""
        for n, system_out, extra in cases:
            body += f'<testcase name="{escape(n)}" classname="{CLS}" time="1">{extra}<system-out>{escape(system_out)}</system-out></testcase>'
        with open(os.path.join(self.results, name), "w", encoding="utf-8") as f:
            f.write(f'<?xml version="1.0"?><testsuite name="{CLS}" tests="{len(cases)}">{body}</testsuite>')

    def good(self):
        return [
            ("C02M-L1a five", out("C02M-L1a"), ""),
            ("C02M-L1b order", out("C02M-L1b", extra="C02M-ORDER C02M-L1b: opened @1"), ""),
            ("C02M-A05t1600 timed", out("C02M-A05t1600", extra="C02M-TIMING C02M-A05t1600: T0=8 target=+1600 changed=+1601"), ""),
        ]

    def run_table(self):
        return t.table(self.cases, self.results, sha="abc", run="1", status="success")

    def row(self, text, name):
        return next(line for line in text.splitlines() if line.startswith(f"| {name} |"))

    def test_complete_run_in_budget_passes(self):
        self.write(self.good())
        passed, text = self.run_table()
        self.assertTrue(passed, text)
        self.assertTrue(text.startswith("C02 계량 묶음: 통과"))
        self.assertIn("C02 통과를 선언하지 않는다", text)
        self.assertIn("순서 확보", self.row(text, "C02M-L1b order"))
        self.assertIn("시점 확보", self.row(text, "C02M-A05t1600 timed"))

    def test_over_budget_failure_is_over(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a", verdict=OVER), '<failure message="api excess 10023 &gt; 10000"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        line = self.row(text, "C02M-L1a five")
        self.assertIn("| failure | 초과 | api 10023", line)

    def test_failure_message_alone_is_partial(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a", verdict=None), '<failure message="api excess 10206 &gt; 10000"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("부분 계량 | api 10206 (실패 메시지만, 나머지 미계량)", self.row(text, "C02M-L1a five"))

    def test_other_failure_without_verdict_is_unmeasured(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a", verdict=None, timeline=False), '<failure message="timed out: x"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        line = self.row(text, "C02M-L1a five")
        self.assertIn("| failure | 미계량 |", line)
        self.assertIn("누락", line)

    def test_missing_row_fails(self):
        self.write(self.good()[:2])
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("missing 1", text.splitlines()[0])
        self.assertIn("| missing | 미계량 |", self.row(text, "C02M-A05t1600 timed"))

    def test_duplicate_and_unlisted_fail(self):
        rows = self.good() + [("C02M-L1a five", out("C02M-L1a"), ""), ("C02M-X9 extra", out("C02M-X9"), "")]
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("중복 1", text.splitlines()[0])
        self.assertIn("미등록 1", text.splitlines()[0])
        self.assertIn("not in the approved list: C02M-X9 extra", text)

    def test_error_and_skip_fail(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a"), '<error message="boom"/>')
        rows[1] = ("C02M-L1b order", out("C02M-L1b"), "<skipped/>")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| error |", self.row(text, "C02M-L1a five"))
        self.assertIn("| skipped |", self.row(text, "C02M-L1b order"))

    def test_no_xml_and_unreadable_xml_fail(self):
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("XML 없음/파싱 실패 1", text.splitlines()[0])
        with open(os.path.join(self.results, "TEST-bad.xml"), "w", encoding="utf-8") as f:
            f.write("<testsuite")
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("unreadable XML TEST-bad.xml", text)

    def test_order_not_secured_fails(self):
        rows = self.good()
        rows[1] = ("C02M-L1b order", out("C02M-L1b"), '<failure message="C02M-L1b: 순서 미확보 — x"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("순서 미확보", self.row(text, "C02M-L1b order"))
        self.assertIn("순서·시점 미확보 1", text.splitlines()[0])

    def test_timeline_missing_fails_even_in_budget(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a", timeline=False), "")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| pass | 통과 |", self.row(text, "C02M-L1a five"))
        self.assertIn("| 누락 |", self.row(text, "C02M-L1a five"))

    def test_timing_not_secured_fails(self):
        rows = self.good()
        rows[2] = ("C02M-A05t1600 timed", out("C02M-A05t1600", verdict=None),
                   '<failure message="C02M-A05t1600: the change started within 100 ms of its target (target +1600, changed +1900)"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("시점 미확보", self.row(text, "C02M-A05t1600 timed"))

    def test_pre_timing_not_secured_fails(self):
        rows = self.good()
        # A05tpre: its timing line is printed, but the change started too long after its preconditions.
        rows[2] = ("C02M-A05t1600 timed",
                   out("C02M-A05t1600", extra="C02M-TIMING C02M-A05t1600: T0=8 preconditionsDone=+1650 generationChange=+1800"),
                   '<failure message="C02M-A05t1600: the change started within 100 ms of its preconditions (preconditions +1650, changed +1800)"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("시점 미확보", self.row(text, "C02M-A05t1600 timed"))

    def test_each_row_reads_only_its_own_output(self):
        rows = self.good()
        # The L1a case carries the L1b verdict only: L1a must not borrow it, and L1b must not borrow L1a's.
        rows[0] = ("C02M-L1a five", out("C02M-L1b", verdict=OVER), "")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| pass | 미계량 |", self.row(text, "C02M-L1a five"))
        self.assertIn("| pass | 통과 |", self.row(text, "C02M-L1b order"))

    def test_order_line_missing_is_not_secured(self):
        rows = self.good()
        rows[1] = ("C02M-L1b order", out("C02M-L1b"), "")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("순서 미확보", self.row(text, "C02M-L1b order"))

    def test_output_only_at_suite_level_is_unmeasured(self):
        rows = [(n, "", extra) for n, _, extra in self.good()]
        self.write(rows)
        with open(os.path.join(self.results, "TEST-run.xml"), encoding="utf-8") as f:
            xml = f.read()
        suite_out = escape(out("C02M-L1a"))
        with open(os.path.join(self.results, "TEST-run.xml"), "w", encoding="utf-8") as f:
            f.write(xml.replace("</testsuite>", f"<system-out>{suite_out}</system-out></testsuite>"))
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| pass | 미계량 |", self.row(text, "C02M-L1a five"))

    def test_timing_premise_failure_is_not_secured(self):
        rows = self.good()
        rows[2] = ("C02M-A05t1600 timed", out("C02M-A05t1600", verdict=None, timeline=False),
                   '<failure message="C02M-A05t1600: premise: the change time is still ahead (now 1914, T0 271, target 1871)"/>')
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("시점 미확보", self.row(text, "C02M-A05t1600 timed"))

    def test_run_status_other_than_success_fails(self):
        self.write(self.good())
        passed, text = t.table(self.cases, self.results, sha="abc", run="1", status="failure")
        self.assertFalse(passed, text)
        self.assertIn("실행 상태 failure 1", text.splitlines()[0])
        passed, _ = t.table(self.cases, self.results)
        self.assertTrue(passed)

    def test_missing_rows_without_order_or_timing_count_no_evidence_gap(self):
        with open(self.cases, "w", encoding="utf-8") as f:
            json.dump({"class": CLS, "cases": ROWS + ["C02M-K1a socket"]}, f)
        self.write(self.good())
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| missing | 미계량 |  | 누락 | 해당 없음 |", self.row(text, "C02M-K1a socket"))
        self.assertNotIn("순서·시점 미확보", text.splitlines()[0])

    def test_incomplete_verdict_is_unmeasured(self):
        rows = self.good()
        no_refused = "Verdict(apiExcessMilli=9000, wsExcessMilli=0, apiInFlight=3, answered429=0)"
        no_ws = "Verdict(apiExcessMilli=9000, apiInFlight=3, refused=[], answered429=0)"
        rows[0] = ("C02M-L1a five", out("C02M-L1a", verdict=no_refused), "")
        rows[1] = ("C02M-L1b order", out("C02M-L1b", verdict=no_ws, extra="C02M-ORDER C02M-L1b: x"), "")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("| pass | 미계량 | api 9000 / ws 0 / in-flight 3 / refused 미계량 / 429 0 |", self.row(text, "C02M-L1a five"))
        self.assertIn("| pass | 미계량 | api 9000 / ws 미계량 /", self.row(text, "C02M-L1b order"))

    def test_timeline_missing_is_summarised(self):
        rows = self.good()
        rows[0] = ("C02M-L1a five", out("C02M-L1a", timeline=False), "")
        self.write(rows)
        passed, text = self.run_table()
        self.assertFalse(passed)
        self.assertIn("timeline 미확보 1", text.splitlines()[0])

    def test_reachability_and_comparison_evidence_are_listed(self):
        self.write(self.good())
        _, text = self.run_table()
        self.assertIn("| C02M-A05t1600 | 판단 보류 — 실제 인증·UI 경로 근거 미확보 |", text)
        self.assertIn("A03a_burst_excess.xml — api excess 10.023", text)
        self.assertIn("RT01-A05_merged_identity_change_1600ms_after_cold_start.xml — api excess 10.206", text)
        self.assertIn("실행 checkout SHA: abc", text)

    def test_cli_exit_codes(self):
        self.write(self.good())
        self.assertEqual(0, t.main(["x", self.cases, self.results, "--sha", "abc"]))
        self.write(self.good()[:1])
        self.assertEqual(1, t.main(["x", self.cases, self.results]))
        self.assertEqual(2, t.main(["x", self.cases]))


HERE = os.path.dirname(os.path.abspath(__file__))


class BetaListTest(unittest.TestCase):
    """The lists as they are in this repository: 13 rows without KRX, and the beta's 27 rows with W09's eleven and D5's one after them."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        with open(os.path.join(HERE, "c02_measurement_cases.beta_final.json"), encoding="utf-8") as f:
            self.beta = json.load(f)["cases"]

    def judge(self, cases, broken=(), changed=None, run="1-1-final", sha="a" * 40, named=None):
        """The table for [cases]: every row good, but for [broken] ones (over the budget, then missing), [changed] W09 lines
        and the W09 rows that carry a candidate of their own in [named]."""
        made = {}
        for name in cases:
            label = t.label_of(name)
            extra = f"C02M-ORDER {label}: x" if label in t.ORDER_ROWS else f"C02M-TIMING {label}: x" if label.startswith(t.TIMING_PREFIX) else ""
            made[name] = out(label, extra=extra), ""
        records, rest = w09.sample()
        for name in cases:
            label = t.label_of(name)
            if label.startswith(t.W09_PREFIX):
                # The sample keeps two of the six N rows. N4 is N1's shape, the three with a graph are N6's.
                source = label if label in records else t.W09_PREFIX + ("N1" if label.endswith("N4") else "N6")
                own = {"input": label[len(t.W09_PREFIX):], **({"candidate": named[label]} if label in (named or {}) else {})}
                record = [[kind, {**body, **own} if kind == "ID" else body] for kind, body in records[source]]
                lines = (changed or {}).get(label, lambda whole: whole)(w09.lines_of(label, record))
                timeline = [] if label.endswith("BASE") else [f"CUT-C02 {label} timeline: x"]
                made[name] = "\n".join(lines + timeline + [line.replace(source, label) for line in rest[source]]), ""
        if broken:
            made[broken[0]] = out(t.label_of(broken[0]), verdict=OVER), '<failure message="api excess 10023 &gt; 10000"/>'
            del made[broken[1]]
        body = "".join(f'<testcase name="{escape(n)}" classname="{CLS}" time="1">{extra}<system-out>{escape(o)}</system-out></testcase>'
                       for n, (o, extra) in made.items())
        with open(os.path.join(self.dir.name, "TEST-run.xml"), "w", encoding="utf-8") as f:
            f.write(f'<?xml version="1.0"?><testsuite name="{CLS}">{body}</testsuite>')
        listed = os.path.join(self.dir.name, "cases.json")
        with open(listed, "w", encoding="utf-8") as f:
            json.dump({"class": CLS, "cases": cases}, f)
        return t.table(listed, self.dir.name, sha=sha, run=run, status="success")

    def test_the_beta_list_is_the_old_27_and_then_the_eleven_and_d5(self):
        self.assertEqual((39, 39), (len(self.beta), len(set(self.beta))))
        self.assertEqual("284aec7567a92e86b0a9f5b964b4723401bd7cbf17d6ac09e4dcee4e0f31bdb8", hashlib.sha256("\n".join(self.beta[:27]).encode()).hexdigest())
        self.assertEqual("0f2578da96ee016bd801a652c7f3ffe6f1a8c51dfac5f8e169566803f3e21501", hashlib.sha256("\n".join(self.beta[27:38]).encode()).hexdigest())
        self.assertEqual(["C02M-D5 a return to the foreground asks once in a long hold and neither right after the start nor during a handover"], self.beta[38:])

    def test_the_lists_without_w09_print_what_they_printed_before_it(self):
        """The hashes are of the tool's own output at 47935baf, before it knew W09."""
        with open(os.path.join(HERE, "c02_measurement_cases.json"), encoding="utf-8") as f:
            off = json.load(f)["cases"]
        self.assertEqual(13, len(off))
        for cases, broken, before in ((off, (), "7f39e77989499e6bc503c24ebd0460de772d45b7c94bdd81f22321787861becd"), (off, (off[0], off[-1]), "a53e92985f38a9854a3b0d2658c85c3b8a479089ef257578fb614171ad1323e3"),
                                      (self.beta[:27], (), "47863abe4a34a574d436efe6ce8875d57e3e1423b6dffd9da4df9a614466ad27"), (self.beta[:27], (self.beta[0], self.beta[26]), "d3094f4cee937d6fa61bd2e24cbb0d2f2520c94f71917e7cab26ba89a97d46bf")):
            passed, text = self.judge(cases, broken)
            self.assertEqual((not broken, before), (passed, hashlib.sha256(text.encode()).hexdigest()), text)

    def test_all_39_rows_pass_together(self):
        passed, text = self.judge(self.beta)
        self.assertTrue(passed, text)
        self.assertEqual("C02 계량 묶음: 통과", text.splitlines()[0])
        self.assertEqual(11, sum(line.endswith("| 완전 |") for line in text.splitlines()))

    def test_one_truncated_row_or_an_unnamed_run_stops_the_39(self):
        for name in self.beta[27:38]:
            label = t.label_of(name)
            passed, text = self.judge(self.beta, changed={label: lambda whole: whole[:-1]})
            # A source row that is not whole takes BASE down with it.
            lost = 2 if label[len(t.W09_PREFIX):] in ("F", "L1", "L2", "B2") else 1
            self.assertEqual((False, f"C02 계량 묶음: 미통과 (W09 증거 미완 {lost})"), (passed, text.splitlines()[0]))
            self.assertEqual(lost, 11 - sum(line.endswith("| 완전 |") for line in text.splitlines()), text)
        self.assertEqual("C02 계량 묶음: 미통과 (W09 증거 미완 11)", self.judge(self.beta, run="1-2-final")[1].splitlines()[0])

    def test_no_sha_and_a_short_sha_the_row_agrees_with_both_stop_the_39(self):
        n1, short = t.W09_PREFIX + "N1", "a" * 12
        for sha, named in (("", None), (short, {n1: short})):
            passed, text = self.judge(self.beta, sha=sha, named=named)
            self.assertFalse(passed, sha)
            self.assertTrue(text.startswith("C02 계량 묶음: 미통과"), text.splitlines()[0])
            self.assertTrue(any(n1 in line and "--sha는 40자리 소문자 SHA" in line for line in text.splitlines()), text)


if __name__ == "__main__":
    unittest.main()
