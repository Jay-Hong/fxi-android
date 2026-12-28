"""Pure-stdlib tests of c02_w09_evidence. The records are what W09EvidenceTest's Kotlin wrote, so both sides read the same bytes."""
import contextlib
import io
import json
import os
import tempfile
import unittest
from collections import Counter
from unittest import mock
from xml.sax.saxutils import escape

import c02_measurement_table as t
import c02_w09_evidence as w

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SAMPLE = os.path.join(ROOT, "app/src/test/resources/krx/w09/evidence_sample.r1.txt")
SHA, RUN = "a" * 40, "1-1-final"
B = w.PREFIX
OTHER_RUN = "00000000-0000-4000-8000-000000000002"
DEDICATED = {"raisedAt": 1, "origin": "SCHEDULED", "reapprovalOnly": True, "reservation": None, "attempt": 1, "source": None, "class": "DEDICATED"}


def sample():
    """label -> [[kind, body]], without END; and the rest of what each testcase printed."""
    records, rest = {}, {}
    with open(SAMPLE, encoding="utf-8") as f:
        for line in f.read().splitlines():
            if line.startswith("W09 "):
                _, label, kind, text = line.split(" ", 3)
                if kind != "END":
                    records.setdefault(label, []).append([kind, json.loads(text)])
            else:
                rest.setdefault(line.split(" ")[1], []).append(line)
    return records, rest


def lines_of(label, record):
    lines = [f"W09 {label} {kind} " + json.dumps(body, ensure_ascii=False, separators=(",", ":")) for kind, body in record]
    end = {"counts": dict(Counter(kind for kind, _ in record)), "sha256": w.hashlib.sha256("".join(s + "\n" for s in lines).encode()).hexdigest()}
    return lines + [f"W09 {label} END " + json.dumps(end, separators=(",", ":"))]


class W09EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.records, self.rest = sample()
        self.lines, self.children, self.repeats = {}, {}, {}
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.results = os.path.join(self.dir.name, "results")
        os.makedirs(self.results)

    # ---- changing what was printed

    def of(self, name, line, **match):
        return [b for k, b in self.records[B + name] if k == line and all(b.get(key) == value for key, value in match.items())]

    def event(self, name, kind, at, /, **ref):
        record = self.records[B + name]
        place = next((n for n, (k, b) in enumerate(record) if k == "EVENT" and b["at"] > at), len(record))
        record.insert(place, ["EVENT", {"at": at, "kind": kind, "ref": ref}])

    def like(self, name, kind, at, /, **changes):
        """One more event of [kind], as the row's last one but for [changes]."""
        self.event(name, kind, at, **{**self.of(name, "EVENT", kind=kind)[-1]["ref"], **changes})

    def ask(self, name, at, /, answered=None, **changes):
        """One more query with all that a query brings, its own send and an answer: as the row's last one but for [changes]."""
        self.like(name, "QUERY", at, **changes)
        query = next(e["ref"] for e in self.of(name, "EVENT", kind="QUERY") if e["ref"]["order"] == changes["order"])
        ref = {"query": query["order"], "why": "more", **{mine: query[its] for mine, its in [w.QUERY_REFS.get(query["class"], ("attempt", "attempt"))]}}
        self.records[B + name].append(["SEND", {**self.of(name, "SEND", key="/api/entitlements")[-1], "start": at, "end": at, "bodyEnd": at + 1,
                                                "origin": query["class"], "ref": ref}])
        self.like(name, "ANSWER", at + 1 if answered is None else answered, query=query["order"])

    def counted(self, name, fact):
        """One more of what the row counted before it wrote its record. [rewrite] leaves these alone, as it could not know them."""
        next(b for b in self.of(name, "FACT") if b["name"] == fact)["value"] += 1

    def permit(self, name, at, /, **changes):
        self.like(name, "PERMIT", at, **changes)
        self.counted(name, "permits-issued-count")

    def subscribe(self, name, at, /, **changes):
        """One more subscribe with the accepted ACK that a subscribe brings."""
        self.like(name, "K_SUBSCRIBE", at, **changes)
        self.like(name, "K_ACK", at, request=changes["request"], accepted=True)
        self.counted(name, "krx-subscribes-count")

    def without(self, name, gone):
        """The row's record without every line [gone] picks, its own figures made to agree again."""
        self.records[B + name][:] = [entry for entry in self.records[B + name] if not gone(*entry)]
        self.rewrite(name)

    def rewrite(self, name):
        """Makes the row's own figures agree with its sends and events again, so that only the change itself can be found."""
        record = self.records[B + name]
        sends = sorted(self.of(name, "SEND"), key=lambda s: s["start"])
        for i, (send, (excess, no)) in enumerate(zip(sends, w.per_send([(s["zone"], s["start"]) for s in sends]))):
            send.update(i=i, excess=excess, rejected=no)
        self.of(name, "RECEIVED")[0].clear()
        self.of(name, "RECEIVED")[0].update(Counter(s["key"] for s in sends))
        found = w.windows(sends, self.of(name, "EVENT"))
        rest = [entry for entry in record if entry[0] not in ("SEND", "WINDOW")]
        record[:] = rest[:1] + [["SEND", s] for s in sends] + rest[1:] + [["WINDOW", {"metric": m, "max": n}] for m, n in found.items()]
        v = w.budget(sends)
        self.rest[B + name] = [f"CUT-C02 {B + name} verdict: Verdict(apiExcessMilli={v['api']}, wsExcessMilli={v['ws']}, apiInFlight={v['inFlight']}, "
                               f"refused=[{', '.join(map(str, v['refused']))}], answered429={v['429']}, apiInFlightHeaders=1, apiInFlightBodies=1)"]

    # ---- reading it back

    def write(self):
        body = ""
        for label, record in self.records.items():
            printed = self.lines.get(label, lines_of(label, record)) + ([] if label == w.BASE else [f"CUT-C02 {label} timeline: x"]) + self.rest[label]
            case = (f'<testcase name="{label} sample" classname="{w.CLS}" time="1">{self.children.get(label, "")}'
                    f'<system-out>{escape(chr(10).join(printed))}</system-out></testcase>')
            body += case * self.repeats.get(label, 1)
        with open(os.path.join(self.results, "TEST-run.xml"), "w", encoding="utf-8") as f:
            f.write(f'<?xml version="1.0"?><testsuite name="{w.CLS}">{body}</testsuite>')

    def rows(self):
        self.write()
        rows = w.read_rows(list(self.records), t.read_cases(self.results, w.CLS))
        return rows, w.finish(rows)

    def found(self, name, state, *problems):
        row = self.rows()[0][B + name]
        self.assertEqual(state, row.state, row.problems)
        for problem in problems:
            self.assertTrue(any(problem in p for p in row.problems), f"{problem!r} not in {row.problems}")
        self.assertFalse(row.ok)
        return row

    def table(self, sha=SHA, run=RUN):
        self.write()
        cases = os.path.join(self.dir.name, "cases.json")
        with open(cases, "w", encoding="utf-8") as f:
            json.dump({"class": w.CLS, "cases": [f"{label} sample" for label in self.records]}, f)
        return t.table(cases, self.results, sha=sha, run=run, status="success")

    # ---- the record

    def test_what_kotlin_wrote_is_complete_and_passes(self):
        rows, greatest = self.rows()
        self.assertEqual({}, {label: (row.state, row.problems) for label, row in rows.items() if not row.ok})
        self.assertEqual(set(w.SOURCES), set(greatest))
        self.assertGreater(greatest[B + "F"], 0)
        self.assertEqual(0, greatest[B + "B2"])
        passed, text = self.table()
        self.assertTrue(passed, text)
        self.assertEqual(len(rows), sum(line.endswith("| 완전 |") for line in text.splitlines()))

    def test_a_cut_or_altered_record_is_truncated(self):
        whole = lines_of(B + "N1", self.records[B + "N1"])
        send = next(n for n, line in enumerate(whole) if " SEND " in line)
        counts = json.loads(whole[-1].split(" ", 3)[3])["counts"]
        typed = whole[:-1] + [whole[-1].replace(json.dumps(counts, separators=(",", ":")), json.dumps({**counts, "ID": True}, separators=(",", ":")))]
        self.assertNotEqual(whole, typed)
        for cut in (whole[:-1], whole[:send] + whole[send + 1:], whole + whole[-1:], whole[:-1] + [whole[-1], whole[send]], [],
                    whole[:send] + ["another line"] + whole[send:], typed,
                    whole[:send] + [whole[send].replace('"start":0', '"start":1')] + whole[send + 1:], [whole[0].replace("N1", "N2")] + whole[1:]):
            self.lines[B + "N1"] = cut
            self.found("N1", w.TRUNCATED)

    def test_the_identity_comes_first_and_a_row_has_only_its_own_kinds(self):
        record = self.records[B + "N1"]
        record.insert(1, record.pop(0))
        self.found("N1", w.FIELDS, "첫 줄")
        for name, other, kind in (("N1", "BASE", "SOURCE"), ("N1", "BASE", "DIFF"), ("BASE", "N1", "SEND"), ("BASE", "N1", "EVENT")):
            with self.subTest(f"{kind} in {name}"):
                self.records, self.rest = sample()
                self.records[B + name].append([kind, self.of(other, kind)[0]])
                self.found(name, w.FIELDS, "이 행에 없는")
        self.records, self.rest = sample()
        self.of("N1", "ID")[0]["run"] = "same"
        self.found("N1", w.FIELDS, "run의 꼴")

    def test_a_missing_or_second_verdict_is_truncated(self):
        verdict = self.rest[B + "N1"]
        for printed in ([], verdict * 2):
            self.rest[B + "N1"] = printed
            self.found("N1", w.TRUNCATED, "verdict")

    def test_a_verdict_that_is_not_numbers_is_not_complete(self):
        for name in ("N1", "BASE"):
            printed = self.rest[B + name]
            for refused in ("x", "1, x", ","):
                with self.subTest(f"{name} {refused}"):
                    self.rest[B + name] = [line.replace("refused=[]", f"refused=[{refused}]") for line in printed]
                    self.assertNotEqual(printed, self.rest[B + name])
                    self.found(name, w.FIELDS, "refused")
                    self.assertFalse(self.table()[0])
                    self.rest[B + name] = printed

    def test_a_verdict_is_read_whole_or_not_at_all(self):
        for name in ("N1", "BASE"):
            printed = self.rest[B + name]
            for was, now in (("answered429=0", "answered429=0.5"), ("answered429=0", "answered429=-0"), ("apiInFlight=2", "apiInFlight=2.5"),
                             ("apiExcessMilli=1610", "apiExcessMilli=" + "9" * 5_000), ("apiInFlightBodies=2)", "apiInFlightBodies=2, more=1)")):
                with self.subTest(f"{name} {now[:40]}"):
                    self.rest[B + name] = [line.replace(was, now) for line in printed]
                    self.assertNotEqual(printed, self.rest[B + name])
                    self.found(name, w.FIELDS, "verdict")
                    self.assertFalse(self.table()[0])
                    self.rest[B + name] = printed
            whole = next(line for line in printed if " verdict:" in line)
            for what, extra, state in (("a second line cut short", [whole[:-9]], w.TRUNCATED), ("a tail", None, w.FIELDS)):
                with self.subTest(f"{name} {what}"):
                    self.rest[B + name] = [whole + "x" if line == whole else line for line in printed] if extra is None else printed + extra
                    self.found(name, state, "verdict 줄")
                    self.rest[B + name] = printed

    def test_a_key_written_twice_is_refused(self):
        for name, kind, was, now in (("N1", "RECEIVED", '"/ws":1', '"/ws":true,"/ws":1'), ("BASE", "SOURCE", '"ws":0', '"ws":false,"ws":0')):
            with self.subTest(f"{name} {kind}"):
                label = B + name
                lines = lines_of(label, self.records[label])[:-1]
                place = next(n for n, line in enumerate(lines) if line.startswith(f"W09 {label} {kind} "))
                self.assertIn(was, lines[place])
                lines[place] = lines[place].replace(was, now, 1)
                end = {"counts": dict(Counter(k for k, _ in self.records[label])), "sha256": w.hashlib.sha256("".join(s + "\n" for s in lines).encode()).hexdigest()}
                self.lines[label] = lines + [f"W09 {label} END " + json.dumps(end, separators=(",", ":"))]
                self.found(name, w.FIELDS, "키가 겹침")
                self.lines = {}
        whole = lines_of(B + "N1", self.records[B + "N1"])
        self.lines[B + "N1"] = whole[:-1] + [whole[-1].replace('{"counts"', '{"sha256":"","counts"', 1)]
        self.found("N1", w.TRUNCATED, "END를 읽을 수 없음")

    def test_a_boolean_is_no_number(self):
        def source():
            return self.of("BASE", "SOURCE", row=B + "F")[0]["verdict"]

        self.of("N1", "RECEIVED")[0]["/ws"] = True
        self.found("N1", w.FIELDS, "수신 횟수")
        self.records, self.rest = sample()
        source()["ws"] = False
        self.found("BASE", w.FIELDS, "SOURCE verdict: ws")
        for refused in ([True], 0, None):
            self.records, self.rest = sample()
            source()["refused"] = refused
            self.found("BASE", w.FIELDS, "refused가 정수 목록이 아님")

    def test_every_required_field_is_needed_and_typed(self):
        def body(spec):
            values = {"int": 1, "bool": True, "str": "x", "id": "x", "obj": {}, "any": None}
            pairs = [item.partition(":")[::2] for item in spec.split()]
            return {name: values.get(kind.rstrip("?"), kind.rstrip("?").split("|")[0]) for name, kind in pairs}

        for name, spec in [*w.LINES.items(), *w.ORIGINS.items(), *w.EVENTS.items()]:
            good = body(spec)
            w.fields(name, good, spec)
            for field, _, kind in (item.partition(":") for item in spec.split()):
                for bad in ({k: v for k, v in good.items() if k != field}, {**good, field: ["?"]}, {**good, field: None}):
                    if field in bad and (kind == "any" or bad[field] is None and kind.endswith("?")):
                        w.fields(name, bad, spec)
                    else:
                        with self.assertRaises(w.Broken, msg=f"{name}.{field} {bad.get(field, 'missing')}") as broken:
                            w.fields(name, bad, spec)
                        self.assertEqual(w.FIELDS, broken.exception.state)

    def test_a_record_with_a_reference_missing_is_not_complete(self):
        del self.of("N1", "SEND", origin="K_LADDER")[0]["ref"]["issue"]
        self.found("N1", w.FIELDS, "issue")

    def test_a_general_send_names_one_real_thing_and_a_replay_a_number(self):
        for change in ({"topic": None}, {"topic": "fx", "generation": 1}, {}, {"topic": "fx", "replay": 0}, {"topic": "fx", "replay": True}):
            with self.subTest(change):
                self.records, self.rest = sample()
                self.of("N1", "SEND", origin="GENERAL", zone="api")[0]["ref"] = change
                self.found("N1", w.FIELDS)
        self.of("N1", "SEND", origin="GENERAL", zone="api")[0]["ref"] = {"topic": "fx", "replay": 1}
        self.assertTrue(self.rows()[0][B + "N1"].ok)

    def test_an_exchange_ends_after_it_starts(self):
        for change in ({"bodyEnd": -1}, {"end": 31}):
            self.records, self.rest = sample()
            self.of("N1", "SEND")[0].update(change)
            self.found("N1", w.MISMATCH, "순서가 다름")

    def test_a_handover_without_its_refusal_is_not_complete(self):
        for field in ("source", "reservation"):
            with self.subTest(field):
                self.records, self.rest = sample()
                next(e["ref"] for e in self.of("N1", "EVENT", kind="QUERY") if e["ref"]["class"] == "HANDOVER_FE")[field] = None
                self.found("N1", w.FIELDS)

    def test_an_unverified_origin_is_not_proved(self):
        self.of("N1", "SEND", origin="GENERAL")[0].update(origin="UNVERIFIED", ref={"why": "two registrations"})
        self.found("N1", w.ORIGIN, "two registrations")
        self.records, self.rest = sample()
        self.of("N1", "EVENT", kind="QUERY")[0]["ref"]["class"] = "UNVERIFIED"
        self.found("N1", w.ORIGIN, "QUERY 1")

    def test_a_forged_figure_is_found(self):
        def verdict():
            self.rest[B + "N1"] = [line.replace("apiInFlight=", "apiInFlight=9") for line in self.rest[B + "N1"]]

        def receipt():
            self.of("N1", "RECEIVED")[0]["/api/entitlements"] -= 1

        for forge in (lambda: self.of("N1", "WINDOW", metric="loop_api")[0].update(max=1), lambda: self.of("N1", "SEND")[3].update(excess=0), verdict, receipt,
                      lambda: self.records[B + "N1"].remove(["WINDOW", self.of("N1", "WINDOW", metric="permit")[0]])):
            self.records, self.rest = sample()
            forge()
            self.found("N1", w.MISMATCH)

    def test_a_reference_to_nothing_is_found(self):
        for name, origin, field, value in (("N6", "HANDOVER_FE", "query", 99), ("N6", "HANDOVER_FE", "reservation", 99), ("N6", "K_LADDER", "ladder", "b99"),
                                           ("N6", "K_LADDER", "permit", 99), ("N6", "FLIP_TAB", "call", "f99"), ("N6", "FLIP_TAB", "registration", "g99"),
                                           ("N6", "FLIP_CATALOG", "registration", "c99"), ("F", "DEDICATED", "attempt", 9), ("B2", "B2_REQUERY", "discarded", 9)):
            with self.subTest(f"{origin} {field}"):
                self.records, self.rest = sample()
                self.of(name, "SEND", origin=origin)[0]["ref"][field] = value
                self.found(name, w.MISMATCH, "SEND")
        self.records, self.rest = sample()
        self.of("N6", "EVENT", kind="FLIP")[0]["ref"]["joined"] = True
        self.found("N6", w.MISMATCH, "flip 합류")
        for change in ({"source": 77}, {"source": 77, "reservation": 77}):
            self.records, self.rest = sample()
            next(e["ref"] for e in self.of("N1", "EVENT", kind="QUERY") if e["ref"]["class"] == "HANDOVER_FE").update(change)
            self.found("N1", w.MISMATCH, "원 거절")
        self.records, self.rest = sample()
        self.of("N1", "EVENT", kind="REFUSAL")[0]["ref"]["valid"] = False
        self.found("N1", w.MISMATCH, "원 거절")
        self.records, self.rest = sample()
        next(e["ref"] for e in self.of("F", "EVENT", kind="QUERY") if e["ref"]["class"] == "DEDICATED")["origin"] = "CALLER"
        self.rewrite("F")
        self.found("F", w.MISMATCH, "전용 분류")

    def ask_return(self, **changes):
        self.ask("F", 21_000, **{"order": 100, "raisedAt": None, "origin": "FOREGROUND_RETURN", "intent": "IF_STALE", "reapprovalOnly": False,
                                 "reservation": None, "attempt": 1, "source": None, "class": "FOREGROUND_RETURN", **changes})

    def test_a_return_to_the_foreground_is_its_own_query_and_no_other_is_one(self):
        def judged(**changes):
            self.records, self.rest = sample()
            self.ask_return(**changes)
            self.rewrite("F")
            return self.rows()[0][B + "F"]

        row = judged()
        self.assertTrue(row.ok, row.problems)
        self.assertEqual([100], [s["ref"]["query"] for s in self.of("F", "SEND", origin="FOREGROUND_RETURN")])
        # A query said to be one but for a single one of its four marks, its send saying the same; then one that has them all and is not said to be.
        for change in ({"origin": "CALLER"}, {"intent": "FORCE_ENTITLEMENTS"}, {"reapprovalOnly": True}, {"raisedAt": 1}, {"class": "OTHER"}):
            judged(**change)
            self.found("F", w.MISMATCH, "복귀 분류")
        # A return's query cannot be sent as anything else, nor another query as a return.
        judged()
        self.of("F", "SEND", origin="FOREGROUND_RETURN")[0].update(origin="DEDICATED", ref={"query": 100, "attempt": 1})
        self.rewrite("F")
        self.found("F", w.MISMATCH, "조회 분류", "복귀 송신")
        judged()
        self.of("F", "SEND", origin="FOREGROUND_RETURN")[0].update(origin="OTHER", ref={"query": 100, "why": "more"})
        self.rewrite("F")
        self.found("F", w.MISMATCH, "복귀 송신")
        self.records, self.rest = sample()
        send = self.of("F", "SEND", origin="DEDICATED")[0]
        send.update(origin="FOREGROUND_RETURN", ref={"query": send["ref"]["query"]})
        self.rewrite("F")
        self.found("F", w.MISMATCH, "조회 분류")

    def test_an_initial_fp_send_cannot_also_name_a_foreground_return_query(self):
        self.ask_return()
        send = self.of("F", "SEND", origin="FOREGROUND_RETURN")[0]
        self.records[B + "F"].append(["SEND", {**send, "origin": "INITIAL", "ref": {"first": "FP", "id": 100}}])
        self.rewrite("F")
        row = self.found("F", w.MISMATCH, "QUERY 100의 복귀 송신")
        self.assertEqual(1, len(row.problems), row.problems)

    def test_a_foreground_return_send_must_be_in_the_api_zone(self):
        self.ask_return()
        self.of("F", "SEND", origin="FOREGROUND_RETURN")[0]["zone"] = "ws"
        self.rewrite("F")
        row = self.found("F", w.MISMATCH, "QUERY 100의 복귀 송신")
        self.assertEqual(1, len(row.problems), row.problems)

    # ---- the arithmetic

    def test_a_window_is_half_open_and_keeps_equal_times(self):
        self.assertEqual([0, 2, 1, 3], [w.window(x) for x in ([], [0, 59_999], [0, 60_000], [5, 5, 5, 60_005])])
        self.assertIsNone(w.window_inside([1], 0, 59_999))
        self.assertEqual(2, w.window_inside([0, 10, 60_000], 1, 60_001))

    def test_a_refused_send_leaves_its_zone_alone(self):
        each = w.per_send([("api", 0)] * 22 + [("ws", 0), ("api", 1_000)])
        self.assertEqual([(20_000, False), (21_000, True), (0, False), (18_000, False)], each[20:])

    # ---- limits and floors

    def test_one_more_than_each_limit_does_not_pass(self):
        def handover(name):
            last = next(e["ref"] for e in reversed(self.of(name, "EVENT", kind="QUERY")) if e["ref"]["class"] == "HANDOVER_FE")
            for n in range(6):
                self.ask(name, 60_000 + n * 1_000, **{**last, "order": 100 + n})

        def dedicated(name):
            for n in range(13):
                self.ask(name, 20_000 + n * 1_000, order=100 + n, **DEDICATED)

        def permits(name):
            for n in range(5):
                self.permit(name, 20_000 + n, permit=100 + n, reads=0)

        def consumed(name):
            for n in range(6):
                self.permit(name, 20_000 + n, permit=101 + n, counted=False, reads=0)
                self.subscribe(name, 20_000 + n, request=f"x{n}", permit=101 + n, before=100 + n, after=101 + n)

        for name, metric, more in (("N1", "handover_fe", handover), ("N1", "permit", permits), ("N1", "consume_subscribe", consumed), ("F", "dedicated", dedicated),
                                   ("L1", "dedicated_no_retry", dedicated), ("B2", "dedicated", dedicated)):
            with self.subTest(metric):
                self.records, self.rest = sample()
                more(name)
                self.rewrite(name)
                row = self.found(name, w.COMPLETE, f"{metric}: ")
                self.assertIn("(문제 있음)", w.show(row, {}))

    def test_one_more_send_than_each_limit_does_not_pass(self):
        flat = {"HANDOVER_FE": "fe_plus_ladder", "FLIP_TAB": "flip_tab", "FLIP_CATALOG": "flip_catalog"}
        for origin, metric in flat.items():
            with self.subTest(origin):
                self.records, self.rest = sample()
                first = self.of("N6", "SEND", origin=origin)[0]
                self.records[B + "N6"] += [["SEND", {**first, "start": 11_000 + n * 1_000, "end": 11_010 + n * 1_000, "bodyEnd": 11_020 + n * 1_000}] for n in range(w.NORMAL[metric] + 1)]
                self.rewrite("N6")
                self.found("N6", w.COMPLETE, f"{metric}: ")

    def test_the_whole_budget_and_a_ladder_have_limits(self):
        first = self.of("N1", "SEND", origin="GENERAL", zone="api")[0]
        self.records[B + "N1"] += [["SEND", dict(first)] for _ in range(11)]
        self.rewrite("N1")
        self.found("N1", w.COMPLETE, "전체 예산 초과")
        self.records, self.rest = sample()
        ladder = self.of("N1", "SEND", origin="K_LADDER")[0]
        self.records[B + "N1"] += [["SEND", {**ladder, "ref": {**ladder["ref"], "attempt": n}}] for n in (2, 3)]
        self.rewrite("N1")
        self.assertTrue(self.rows()[0][B + "N1"].ok)
        self.records[B + "N1"].append(["SEND", {**ladder, "ref": {**ladder["ref"], "attempt": 3}}])  # a fourth exchange, whatever it is called
        self.rewrite("N1")
        self.found("N1", w.COMPLETE, "물리 시도 4 > 3")
        self.records, self.rest = sample()
        opening = next(s for s in self.of("N1", "SEND", origin="INITIAL") if s["ref"]["first"] == "G1I")  # the first grant's own ladder
        self.records[B + "N1"] += [["SEND", {**opening, "ref": {**opening["ref"], "id": f"i{n}"}}] for n in (101, 102)]
        self.rewrite("N1")
        self.assertTrue(self.rows()[0][B + "N1"].ok)
        self.records[B + "N1"].append(["SEND", {**opening, "ref": {**opening["ref"], "id": "i103"}}])
        self.rewrite("N1")
        self.found("N1", w.COMPLETE, "물리 시도 4 > 3")

    def test_a_renewal_spends_no_permit(self):
        before = self.rows()[0][B + "N1"].windows["consume_subscribe"]
        self.subscribe("N1", 20_000, request="renewal", frame="RENEWAL", before=1, permit=2, after=2)
        self.subscribe("N1", 150, **{**self.of("N1", "EVENT", kind="K_SUBSCRIBE")[0]["ref"], "request": "early", "frame": "OTHER"})
        self.rewrite("N1")
        self.assertEqual(before, self.rows()[0][B + "N1"].windows["consume_subscribe"])

    def test_a_line_written_twice_fills_no_floor(self):
        for name, kind in (("N1", "REFUSAL"), ("N1", "ANSWER"), ("N1", "PERMIT"), ("N1", "K_SUBSCRIBE"), ("N6", "FLIP"), ("F", "ROTATION"), ("F", "SEAL_OPEN")):
            with self.subTest(kind):
                self.records, self.rest = sample()
                last = self.of(name, "EVENT", kind=kind)[-1]
                self.event(name, kind, last["at"], **last["ref"])
                self.rewrite(name)
                self.found(name, w.MISMATCH, f"{kind}의")

    def test_a_row_that_saw_too_little_does_not_pass(self):
        gone = [("N1", "REFUSAL", "REFUSAL"), ("N1", "PERMIT", "permit"), ("N1", "K_SUBSCRIBE", "permit_frame"), ("N1", "ANSWER", "handover_applied"),
                ("N1", "ROTATION", "rotated"), ("N1", "SETTLED", "SETTLED"), ("F", "ROTATION", "rotation_failed"), ("F", "SEAL_OPEN", "SEAL_OPEN"),
                ("F", "ANSWER", "answer_failed"), ("F", "SEGMENT", w.NO_RETRY), ("L1", "LEASE", "LEASE"), ("L2", "SEAL_CLOSE", "SEAL_CLOSE"), ("B2", "SEGMENT", "b2-window")]
        for name, kind, what in gone:
            with self.subTest(f"{name} {kind}"):
                self.records, self.rest = sample()
                self.records[B + name][:] = [entry for entry in self.records[B + name] if entry[0] != "EVENT" or entry[1]["kind"] != kind]
                self.rewrite(name)
                self.found(name, w.MISMATCH, what)

    def test_only_the_right_answers_fill_the_floors(self):
        for name, effect, asked in (("F", "FAILED", "DEDICATED"), ("B2", "DISCARDED", "HANDOVER_FE")):
            with self.subTest(name):
                self.records, self.rest = sample()
                queries = {e["ref"]["order"]: e["ref"]["class"] for e in self.of(name, "EVENT", kind="QUERY")}
                answers = [e["ref"] for e in self.of(name, "EVENT", kind="ANSWER")]
                for answer in answers:
                    if queries[answer["query"]] == asked and answer["effect"] == effect:
                        answer["effect"] = "HIDDEN"
                next(a for a in answers if queries[a["query"]] == "INITIAL")["effect"] = effect
                self.rewrite(name)
                self.found(name, w.MISMATCH, "answer_" + effect.lower())

    def test_b2_is_judged_by_the_whole_budget_when_its_premise_breaks(self):
        row = self.rows()[0][B + "B2"]
        self.assertTrue(row.b2_premise)
        self.assertIn("b2_requery 1≤6", w.show(row, {}))
        asked = next(e["at"] for e in self.of("B2", "EVENT", kind="QUERY") if e["ref"]["class"] == "B2_REQUERY")

        def judged(*events):
            self.records, self.rest = sample()
            for at, changes in events:
                self.ask("B2", at, **changes)
            self.rewrite("B2")
            return self.rows()[0][B + "B2"]

        def more(n):  # n other requeries of the dropped query, each answered
            return [(asked + 100 + i, {"order": 100 + i, "answered": asked + 200 + i}) for i in range(n)]

        self.assertTrue(judged(*more(5)).ok)
        judged(*more(6))
        self.found("B2", w.COMPLETE, "b2_requery: 7 > 6")
        handover = {"class": "HANDOVER_FE", "origin": "CALLER", "order": 200, "binding": 200, "source": 1, "reservation": 1, "attempt": 1}
        row = judged(*more(6), (asked - 1, handover))
        self.assertEqual((False, True), (row.b2_premise, row.ok), row.problems)
        self.assertIn("전제가 깨져", w.show(row, {}))
        self.assertTrue(judged((asked + 5_000, handover)).b2_premise)  # after the requery was answered

        # The same demand once more breaks it only as a scheduled retry after a failed answer.
        again = {"class": "OTHER", "order": 201, "source": None}
        self.assertTrue(judged((asked - 1, {**again, "attempt": 1})).b2_premise)
        self.assertTrue(judged((asked + 5_000, {**again, "attempt": 3})).b2_premise)
        for attempt, holds in ((2, True), (3, False)):
            judged((asked + 5_000, {**again, "attempt": attempt}))
            requery = next(e["ref"]["order"] for e in self.of("B2", "EVENT", kind="QUERY") if e["ref"]["class"] == "B2_REQUERY")
            next(e["ref"] for e in self.of("B2", "EVENT", kind="ANSWER") if e["ref"]["query"] == requery)["effect"] = "FAILED"
            self.rewrite("B2")
            self.assertEqual(holds, self.rows()[0][B + "B2"].b2_premise)

    def test_a_requery_needs_its_dropped_query_before_and_its_answer_after(self):
        def requery():
            return next(e for e in self.of("B2", "EVENT", kind="QUERY") if e["ref"]["class"] == "B2_REQUERY")

        def answer():
            return next(e for e in self.of("B2", "EVENT", kind="ANSWER") if e["ref"]["query"] == requery()["ref"]["order"])

        for why, change in (("앞에 없음", lambda: requery()["ref"].update(source=99)), ("앞에 없음", lambda: requery()["ref"].update(source=requery()["ref"]["order"])),
                            ("뒤에 없음", lambda: self.records[B + "B2"].remove(["EVENT", answer()])), ("뒤에 없음", lambda: answer().update(at=requery()["at"] - 1))):
            self.records, self.rest = sample()
            change()
            self.rewrite("B2")
            self.found("B2", w.MISMATCH, why)

    def test_a_requery_follows_a_handover_of_the_same_demand_whose_answer_met_another_fence(self):
        def query(kind):
            return next(e for e in self.of("B2", "EVENT", kind="QUERY") if e["ref"]["class"] == kind)

        def answer(kind):
            return next(e for e in self.of("B2", "EVENT", kind="ANSWER") if e["ref"]["query"] == query(kind)["ref"]["order"])

        def undemanded():
            for kind in ("HANDOVER_FE", "B2_REQUERY"):
                query(kind)["ref"].update(raisedAt=None)

        changes = {
            "answered after the requery": lambda: answer("HANDOVER_FE").update(at=query("B2_REQUERY")["at"] + 800),
            "answered before it was asked": lambda: answer("HANDOVER_FE").update(at=query("HANDOVER_FE")["at"] - 1),
            "never answered": lambda: self.records[B + "B2"].remove(["EVENT", answer("HANDOVER_FE")]),
            "not a handover": lambda: (query("B2_REQUERY")["ref"].update(source=query("INITIAL")["ref"]["order"]), answer("INITIAL")["ref"].update(effect="DISCARDED", judgeFence=2),
                                       query("INITIAL")["ref"].update({k: query("B2_REQUERY")["ref"][k] for k in ("binding", "raisedAt", "intent")})),
            "another binding": lambda: query("B2_REQUERY")["ref"].update(binding=9),
            "raised again": lambda: query("B2_REQUERY")["ref"].update(raisedAt=query("B2_REQUERY")["ref"]["raisedAt"] + 1),
            "another intent": lambda: query("B2_REQUERY")["ref"].update(intent="NORMAL"),
            "another reapproval mark": lambda: query("HANDOVER_FE")["ref"].update(reapprovalOnly=True),
            "no demand at all": undemanded,
            "applied": lambda: answer("HANDOVER_FE")["ref"].update(effect="APPLIED"),
            "settled": lambda: answer("HANDOVER_FE")["ref"].update(settled=True),
            "no judging fence": lambda: answer("HANDOVER_FE")["ref"].update(judgeFence=None),
            "the same fence": lambda: answer("HANDOVER_FE")["ref"].update(judgeFence=answer("HANDOVER_FE")["ref"]["startFence"]),
        }
        for what, change in changes.items():
            with self.subTest(what):
                self.records, self.rest = sample()
                change()
                self.rewrite("B2")
                self.found("B2", w.MISMATCH, "answer_discarded 원 인계의")

    def test_a_segments_name_fills_no_other_floor(self):
        for what, kind in (("answer_failed", "ANSWER"), ("rotation_failed", "ROTATION"), ("SEAL_OPEN", "SEAL_OPEN")):
            with self.subTest(what):
                self.records, self.rest = sample()
                for event in self.of("F", "EVENT", kind=kind):
                    if kind == "ANSWER" and event["ref"]["effect"] == "FAILED":
                        event["ref"]["effect"] = "HIDDEN"
                    elif kind != "ANSWER":
                        self.records[B + "F"].remove(["EVENT", event])
                for n in range(9):
                    self.event("F", "SEGMENT", 95_000 + n, name=what, start=95_000 + n, end=95_001 + n)
                self.rewrite("F")
                self.found("F", w.MISMATCH, f"사건 하한 {what}: 0")

    def test_the_seal_rows_have_no_retry_from_end_to_end(self):
        for name in ("L1", "L2"):
            whole = self.of(name, "EVENT", kind="SEGMENT")[0]["ref"]
            for start, end in ((19_000, whole["end"]), (0, whole["end"] - 1), (0, whole["end"] + 1)):
                with self.subTest(f"{name} [{start}, {end})"):
                    self.records, self.rest = sample()
                    self.of(name, "EVENT", kind="SEGMENT")[0]["ref"].update(start=start, end=end)
                    self.rewrite(name)
                    self.found(name, w.MISMATCH, "행 전체")
            self.records, self.rest = sample()
            self.event(name, "SEGMENT", 1, name=w.NO_RETRY, start=1, end=2)
            self.rewrite(name)
            self.found(name, w.MISMATCH, "행 전체")

    def test_no_dedicated_query_or_unfinished_exchange_crosses_settlement(self):
        for name in ("L1", "L2"):
            with self.subTest(name):
                self.records, self.rest = sample()
                self.assertTrue(self.rows()[0][B + name].ok)
                settled = self.of(name, "EVENT", kind="SETTLED")[0]["at"]
                last_query = [
                    e for e in self.of(name, "EVENT", kind="QUERY") if w.is_dedicated(e["ref"])
                ][-1]
                last_query["at"] = settled
                self.rewrite(name)
                self.found(name, w.MISMATCH, "밖의 전용 조회")

                self.records, self.rest = sample()
                self.of(name, "SEND", origin="DEDICATED")[-1]["bodyEnd"] = settled + 1
                self.rewrite(name)
                self.found(name, w.MISMATCH, "미완료 교환")

                self.records, self.rest = sample()
                self.of(name, "EVENT", kind="ANSWER")[-1]["at"] = settled + 1
                self.rewrite(name)
                self.found(name, w.MISMATCH, "정산 범위 밖의 사건")

    def test_the_failed_answer_of_f_is_asked_again_and_its_quiet_span_starts_at_the_first_refusal(self):
        def retry():
            return next(e for e in self.of("F", "EVENT", kind="QUERY") if w.is_dedicated(e["ref"]) and e["ref"]["attempt"] == 2)

        def failed_query():
            asked = next(e for e in self.of("F", "EVENT", kind="ANSWER") if e["ref"]["effect"] == "FAILED")["ref"]["query"]
            return next(e for e in self.of("F", "EVENT", kind="QUERY") if e["ref"]["order"] == asked)

        def left_out(order=None):
            order = order or retry()["ref"]["order"]
            self.records[B + "F"][:] = [
                [k, b] for k, b in self.records[B + "F"]
                if not (k == "SEND" and b["origin"] == "DEDICATED" and b["ref"]["query"] == order)
                and not (k == "EVENT" and (b["kind"] == "QUERY" and b["ref"]["order"] == order or b["kind"] == "ANSWER" and b["ref"]["query"] == order))]

        def moved(name=w.NO_RETRY, **bounds):
            next(e for e in self.of("F", "EVENT", kind="SEGMENT") if e["ref"]["name"] == name)["ref"].update(bounds)

        def short():  # without the query that would then lie in the gap, so that only the length is wrong
            left_out([e for e in self.of("F", "EVENT", kind="QUERY") if w.is_dedicated(e["ref"]) and e["at"] < failed_query()["at"]][-1]["ref"]["order"])
            moved(end=69_999)

        def unsent():
            self.records[B + "F"].remove(["SEND", next(s for s in self.of("F", "SEND", origin="DEDICATED") if s["ref"]["query"] == retry()["ref"]["order"])])

        def failed_second():
            asked = failed_query()["ref"]
            asked["attempt"] = 2
            next(s for s in self.of("F", "SEND", origin="DEDICATED") if s["ref"]["query"] == asked["order"])["ref"]["attempt"] = 2

        def failed_early():
            first = next(e for e in self.of("F", "EVENT", kind="QUERY") if w.is_dedicated(e["ref"]))["ref"]["order"]
            failed = next(e for e in self.of("F", "EVENT", kind="ANSWER") if e["ref"]["effect"] == "FAILED")
            early = next(e for e in self.of("F", "EVENT", kind="ANSWER") if e["ref"]["query"] == first)
            failed["ref"]["effect"], early["ref"]["effect"] = "APPLIED", "FAILED"

        def quiet_into_the_failed_query():
            moved(end=95_010)
            moved("retry", start=95_043)

        def failed_at_once():  # the answer, and with it the second try, in the very instant the first try began
            failed = next(e for e in self.of("F", "EVENT", kind="ANSWER") if e["ref"]["effect"] == "FAILED")
            failed["at"] = retry()["at"] = failed_query()["at"]

        # The segment may open with the pressure cycle, with the failure or with the second try itself.
        for opened in (90_000, 95_003, 95_043, 100_043):
            with self.subTest(retry_from=opened):
                self.records, self.rest = sample()
                moved("retry", start=opened)
                self.rewrite("F")
                row = self.rows()[0][B + "F"]
                self.assertTrue(row.ok, row.problems)

        for what, change, why in (
            ("a segment opened after the second try", lambda: moved("retry", start=100_044), "동일 의무의 전용 재시도"),
            ("a second try as the first began", failed_at_once, "동일 의무의 전용 재시도"),
            ("a segment opened inside the quiet span", lambda: moved("retry", start=89_999), "재시도 없는 구간"),
            ("a quiet span into the failed query", quiet_into_the_failed_query, "재시도 없는 구간"),
            ("a segment ended before the failure", lambda: moved("retry", end=95_043), "재시도 없는 구간"),
            ("a segment past the end", lambda: moved("retry", end=120_001), "재시도 없는 구간"),
            ("an empty segment", lambda: moved("retry", start=120_000), "재시도 없는 구간"),
            ("no retry", left_out, "동일 의무의 전용 재시도"),
            ("another demand", lambda: retry()["ref"].update(raisedAt=92_004), "동일 의무의 전용 재시도"),
            ("the first try again", lambda: retry()["ref"].update(attempt=1), "동일 의무의 전용 재시도"),
            ("a retry before the failure", lambda: retry().update(at=95_020), "동일 의무의 전용 재시도"),
            ("a retry after the segment", lambda: retry().update(at=120_000), "동일 의무의 전용 재시도"),
            ("a retry never sent", unsent, "동일 의무의 전용 재시도"),
            ("a failure of a second try", failed_second, "동일 의무의 전용 재시도"),
            ("a later start", lambda: moved(start=20_000), "재시도 없는 구간"),
            ("a quiet span under a minute", short, "재시도 없는 구간"),
            ("a dedicated query between the spans", lambda: moved(end=75_000), "재시도 없는 구간"),
            ("a failure inside the quiet span", failed_early, "재시도 없는 구간"),
            ("two failures", lambda: next(e for e in self.of("F", "EVENT", kind="ANSWER") if e["ref"]["query"] == retry()["ref"]["order"])["ref"].update(effect="FAILED"),
             "한 건이어야"),
        ):
            with self.subTest(what):
                self.records, self.rest = sample()
                change()
                self.rewrite("F")
                self.found("F", w.MISMATCH, why)

    # ---- what a record without its beginning still shows

    def test_what_went_before_the_busiest_window_cannot_be_left_out(self):
        """The figures are made again from what is left, so only what the rest of the record says of the missing lines can tell."""
        def sealed(name, kind="SEAL_OPEN"):
            return self.of(name, "EVENT", kind=kind)[0]["at"]

        def handover(name):
            return next(e["ref"]["order"] for e in self.of(name, "EVENT", kind="QUERY") if e["ref"]["class"] == "HANDOVER_FE")

        def duty(order, sent_only=False):
            return lambda kind, b: (kind == "SEND" and b["ref"].get("query") == order or not sent_only and kind == "EVENT" and (
                b["kind"] == "QUERY" and b["ref"]["order"] == order or b["kind"] == "ANSWER" and b["ref"]["query"] == order))

        def before(at):
            return lambda kind, b: kind == "SEND" and b["start"] < at or kind == "EVENT" and b["kind"] != "SEGMENT" and b["at"] < at

        def events(*kinds, until=10**9):
            return lambda kind, b: kind == "EVENT" and b["kind"] in kinds and b["at"] <= until

        def either(*several):
            return lambda kind, b: any(one(kind, b) for one in several)

        def ladder(permit, line=False, send=True):
            return lambda kind, b: (send and kind == "SEND" and b["origin"] == "K_LADDER" and b["ref"]["permit"] == permit
                                    or line and kind == "EVENT" and b["kind"] == "LADDER" and b["ref"]["permit"] == permit)

        def frame(permit):
            return lambda kind, b: kind == "EVENT" and (b["kind"] == "K_SUBSCRIBE" and b["ref"]["permit"] == permit or b["kind"] == "K_ACK" and b["ref"]["request"] == f"r{permit}")

        def whole(permit):
            return either(ladder(permit, line=True), frame(permit), lambda kind, b: kind == "EVENT" and b["kind"] == "PERMIT" and b["ref"]["permit"] == permit)

        def last(name):
            return self.of(name, "EVENT", kind="PERMIT")[-1]["ref"]["permit"]

        cases = [case for name in ("L1", "L2") for case in (
            (name, "its permit's read", lambda name: ladder(2), "PERMIT 2의 사다리에서 서버가 받은 송신 1건"),
            (name, "that read's ladder", lambda name: ladder(2, line=True, send=False), "사다리 p"),
            (name, "the ladder with its read", lambda name: ladder(2, line=True), "PERMIT 2의 사다리에서 서버가 받은 송신 1건"),
            (name, "all that the last permit did", lambda name: whole(last(name)), "서버까지 간 필수 허가"),
            (name, "the frame that spent it with its ACK", lambda name: frame(last(name)), "서버까지 간 필수 허가"),
            (name, "the duty", lambda name: duty(handover(name)), "뒤선 인계 조회"),
            (name, "its send alone", lambda name: duty(handover(name), sent_only=True), "의 송신"),
            (name, "the first permit behind it", lambda name: lambda kind, b: kind == "EVENT" and b["kind"] == "PERMIT" and b["ref"]["permit"] == 2, "앞선 허가 2"),
            (name, "all before the seal", lambda name: before(sealed(name)), "앞선 회전"),
            (name, "all until the seal comes off", lambda name: before(sealed(name, "SEAL_CLOSE")), "앞선 봉인"),
        )] + [
            ("B2", "the release", lambda name: events("SEAL_CLOSE"), "해제에서 시작한 b2-window"),
            ("B2", "the release and its rotation", lambda name: lambda kind, b: kind == "EVENT" and (b["kind"] == "SEAL_CLOSE" or b["kind"] == "ROTATION" and b["ref"]["ok"]),
             "해제에서 시작한 b2-window"),
            ("B2", "the reservation", lambda name: events("REFUSAL"), "원 거절"),
            ("B2", "the reservation and its duty", lambda name: either(events("REFUSAL"), duty(handover(name))), "앞에 없음"),
        ]
        for name, what, gone, why in cases:
            with self.subTest(f"{name} without {what}"):
                self.records, self.rest = sample()
                self.without(name, gone(name))
                self.found(name, w.MISMATCH, why)

    def test_no_line_the_others_name_can_be_left_out(self):
        named = {"REFUSAL", "QUERY", "ANSWER", "PERMIT", "K_SUBSCRIBE", "K_ACK", "LADDER", "SEAL_OPEN", "SEAL_CLOSE", "FLIP"}
        for name in ("N1", "N6", "F", "L1", "L2", "B2"):
            for place, (kind, body) in enumerate(self.records[B + name]):
                if not (kind == "EVENT" and body["kind"] in named or kind == "SEND" and "topic" not in body["ref"]):
                    continue
                with self.subTest(f"{name} {body.get('kind', body.get('key'))} {body.get('at', body.get('start'))}"):
                    self.records, self.rest = sample()
                    del self.records[B + name][place]
                    self.rewrite(name)
                    self.found(name, w.MISMATCH)

    def test_what_no_receipt_counts_is_counted_by_the_row(self):
        def over():
            for permit in (5, 6):
                self.permit("N6", 60_000 + permit, permit=permit, reads=0)

        def spent(kind, b):
            return kind == "EVENT" and (b["kind"] == "K_SUBSCRIBE" and b["ref"]["permit"] == 4 or b["kind"] == "K_ACK" and b["ref"]["request"] == "r4")

        over()
        self.rewrite("N6")
        self.found("N6", w.COMPLETE, "permit: 5 > 4")
        for what, change, gone, why in (
            ("a permit nobody used", over, lambda kind, b: kind == "EVENT" and b["kind"] == "PERMIT" and b["ref"]["permit"] == 6, "permits-issued-count [6]"),
            ("a frame with its ACK", lambda: None, spent, "krx-subscribes-count [4]"),
            ("the count of permits", lambda: None, lambda kind, b: kind == "FACT" and b["name"] == "permits-issued-count", "permits-issued-count []"),
            ("the count of frames", lambda: None, lambda kind, b: kind == "FACT" and b["name"] == "krx-subscribes-count", "krx-subscribes-count []"),
        ):
            with self.subTest(what):
                self.records, self.rest = sample()
                change()
                self.without("N6", gone)
                self.found("N6", w.MISMATCH, why)

    def test_l1_goes_on_with_the_permit_that_came_behind_its_seal(self):
        closed = self.of("L1", "EVENT", kind="SEAL_CLOSE")[0]["at"]

        def permit():
            return next(e for e in self.of("L1", "EVENT", kind="PERMIT") if e["ref"]["permit"] == 2)

        def spent():
            return next(e for e in self.of("L1", "EVENT", kind="K_SUBSCRIBE") if e["ref"]["permit"] == 2)

        for what, change in (("issued after the release", lambda: permit().update(at=closed + 1)), ("spent behind the seal", lambda: spent().update(at=closed - 1)),
                             ("two behind the seal", lambda: self.like("L1", "PERMIT", closed - 1, permit=3)),
                             ("another one spent first", lambda: (self.like("L1", "PERMIT", closed + 1, permit=3),
                                                                  self.subscribe("L1", closed + 2, request="r3", permit=3, before=1, after=3)))):
            with self.subTest(what):
                self.records, self.rest = sample()
                change()
                self.rewrite("L1")
                self.found("L1", w.MISMATCH, "해제 뒤 처음 소비된 허가 하나")

    # ---- BASE

    def test_base_needs_each_source_to_have_passed_once(self):
        self.children[B + "L1"] = '<failure message="after publish">x</failure>'
        self.found("BASE", w.MISMATCH, "L1: 원 행이")
        self.children, self.repeats = {}, {B + "L1": 2}
        self.found("BASE", w.MISMATCH, "L1: 원 행이")
        self.repeats = {}
        del self.records[B + "L1"]
        self.found("BASE", w.MISMATCH, "L1: 원 행이")
        self.records, self.rest = sample()
        for n in range(13):
            self.ask("F", 20_000 + n * 1_000, order=100 + n, **DEDICATED)
        self.rewrite("F")
        self.found("F", w.COMPLETE, "dedicated: ")  # complete, but over its limit
        self.found("BASE", w.MISMATCH, "F: 원 행이")

    def test_base_is_built_again_from_its_sources(self):
        def swap(key):
            a, b = diff(zone="api")[:2]
            a[key], b[key] = b[key], a[key]

        diff = lambda **match: self.of("BASE", "DIFF", row=B + "F", **match)
        source = lambda: self.of("BASE", "SOURCE", row=B + "F")[0]
        last = lambda: self.of("BASE", "DIFF", row=B + "F")[-1]
        forges = {
            "hash": lambda: source().update(sha256="0" * 64),
            "order": lambda: source().update(order=99),
            "count": lambda: source().update(dedicatedQueries=0),
            "removed": lambda: source().update(removedSends=source()["removedSends"] + 1),
            "source verdict": lambda: source()["verdict"].update(api=0),
            "diff": lambda: last().update(base=last()["base"] + 1, diff=last()["diff"] - 1),
            "start": lambda: diff()[3].update(start=diff()[3]["start"] - 1),
            "k": lambda: swap("k"),
            "i": lambda: swap("i"),
            "missing": lambda: self.records[B + "BASE"].remove(["DIFF", last()]),
            "run": lambda: self.of("BASE", "ID")[0].update(run=OTHER_RUN),
            "timeline": lambda: self.rest[w.BASE].__setitem__(0, self.rest[w.BASE][0].replace("timeline: ", "timeline: 0")),
            "no timeline": lambda: self.rest[w.BASE].pop(0),
            "early": lambda: self.of("BASE", "ID")[0].update(order=0),
        }
        for what, forge in forges.items():
            with self.subTest(what):
                self.records, self.rest = sample()
                forge()
                self.found("BASE", w.MISMATCH)

    def test_base_names_its_four_sources_and_only_them(self):
        self.of("BASE", "SOURCE")[0]["row"] = B + "N1"
        self.found("BASE", w.FIELDS, "네 줄")
        self.records, self.rest = sample()
        self.of("BASE", "DIFF")[0]["row"] = B + "N1"
        self.found("BASE", w.FIELDS, "모르는 행")

    def test_a_dedicated_retry_left_in_the_baseline_is_found(self):
        """Contract 4.4: the baseline must drop the retry's exchange too, not only the first attempt's."""
        kept = self.of("F", "SEND", origin="DEDICATED")[-1]
        self.records[B + "BASE"].append(["DIFF", {"row": B + "F", "k": 999, "i": kept["i"], "zone": "api", "start": kept["start"], "actual": kept["excess"], "base": 0, "diff": kept["excess"]}])
        self.of("BASE", "SOURCE", row=B + "F")[0]["removedSends"] -= 1
        self.found("BASE", w.MISMATCH, "F DIFF")

    # ---- the bundle

    def test_ci_takes_only_this_candidate_and_this_run(self):
        self.assertTrue(self.table()[0])
        for sha, run in ((SHA[:-1] + "b", RUN), (SHA, "1-2-final"), ("", ""), (SHA, "1-1"), ("LOCAL", "LOCAL-final"), (SHA.upper(), RUN)):
            passed, text = self.table(sha, run)
            self.assertFalse(passed)
            self.assertIn(f"W09 증거 미완 {len(self.records)}", text.splitlines()[0])
            self.assertIn("C02M-W09-BASE: C02M-W09-F: 원 행이", text)
        for body in (b for record in self.records.values() for kind, b in record if kind == "ID"):
            body.update(key="LOCAL", candidate="LOCAL")
        for sha, run in ((SHA, RUN), ("LOCAL", "LOCAL-final")):
            self.assertFalse(self.table(sha, run)[0])

    def test_the_four_sources_and_base_share_one_jvm(self):
        self.of("L2", "ID")[0]["run"] = OTHER_RUN
        self.assertIn("한 JVM", self.table()[1])
        self.records, self.rest = sample()
        self.of("N1", "ID")[0]["run"] = OTHER_RUN
        self.assertTrue(self.table()[0])

    def test_no_written_value_stops_the_bundle(self):
        """Whatever one field holds, the bundle is judged to the end and does not pass. One line stands for all of its shape."""
        shapes = {}
        for label, record in self.records.items():
            for place, (kind, body) in enumerate(record):
                if kind not in ("RECEIVED", "FACT"):
                    shapes.setdefault((kind, body.get("kind"), body.get("origin"), label == w.BASE), (label, place))
        for (label, place) in shapes.values():
            for inner in (None, "ref", "verdict"):
                fields = self.records[label][place][1]
                for key in (fields if inner is None else fields.get(inner) or {}):
                    for value in ([], {}):
                        if value == (fields if inner is None else fields[inner])[key]:
                            continue
                        with self.subTest(f"{label} {self.records[label][place][0]} {inner or ''} {key} {value}"):
                            held = self.records
                            self.records = {**held, label: json.loads(json.dumps(held[label]))}
                            body = self.records[label][place][1]
                            (body if inner is None else body[inner])[key] = value
                            self.assertFalse(self.table()[0])
                            self.records = held

    def test_a_row_without_a_result_is_not_proved(self):
        self.write()
        cases = os.path.join(self.dir.name, "missing.json")
        with open(cases, "w", encoding="utf-8") as f:
            json.dump({"class": w.CLS, "cases": [f"{label} sample" for label in self.records] + [f"{B}N2 absent"]}, f)
        passed, text = t.table(cases, self.results, sha=SHA, run=RUN)
        self.assertFalse(passed)
        self.assertIn("W09 증거 미완 1", text.splitlines()[0])

    def test_a_list_without_w09_rows_never_reaches_this_tool(self):
        cases = os.path.join(self.dir.name, "off.json")
        with open(cases, "w", encoding="utf-8") as f:
            json.dump({"class": w.CLS, "cases": ["C02M-L1a five"]}, f)
        with mock.patch.object(w, "evaluate", side_effect=AssertionError("called")):
            self.assertNotIn("W09", t.table(cases, self.results, sha=SHA, run=RUN)[1])

    def test_the_development_check_says_it_is_not_the_verdict(self):
        def run(*argv):
            out = io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
                return w.main(["tool", *argv]), out.getvalue()

        self.write()
        for name, rows in (("N1", 1), ("BASE", 5)):
            code, text = run(self.results, "--row", B + name)
            self.assertEqual((0, "개발 확인 — 묶음 판정 아님", rows), (code, text.splitlines()[0], text.count("| 완전 |")))
        self.assertEqual(1, run(self.results, "--row", B + "N2")[0])
        self.assertEqual(2, run(self.results)[0])


if __name__ == "__main__":
    unittest.main()
