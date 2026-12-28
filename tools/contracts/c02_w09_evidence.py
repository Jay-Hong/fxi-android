#!/usr/bin/env python3
"""KRX beta W09: reads the evidence lines a W09 row printed and recomputes them (slice 0, format r3).

Usage: c02_w09_evidence.py <junit-xml-dir> --row C02M-W09-<ID>

c02_measurement_table.py calls evaluate() when its list has W09 rows; the usage above is for looking at one row while
developing and is never the bundle's verdict. A row's record is complete when its END line's counts and hash match, every
required reference is there, no send is UNVERIFIED, and the excess of every send, the five budget values, the greatest
60-second windows, the server's own receipts and BASE's differences all come out the same here. The limits are written here a
second time on purpose. State transitions and causes are the Kotlin rows' own assertions and are not judged again. Pure stdlib.
"""
import hashlib
import json
import os
import re
import sys
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from c02_measurement_table import VERDICT, label_of, parse_w09_verdict, read_cases  # noqa: E402

CLS = "com.jay.fxi.budget.PremiumGraphCutoverAcceptanceTest"
PREFIX = "C02M-W09-"
BASE = PREFIX + "BASE"
SOURCES = [PREFIX + n for n in ("F", "L1", "L2", "B2")]
SPAN = 60_000
NO_RETRY = "r1-no-retry"
MAX_EXCESS_MILLI = 10_000
MAX_API_IN_FLIGHT = 10
NARROW_MILLI = 1_000
MAX_LADDER_ATTEMPTS = 3
ZONES = {"api": (3, 20), "ws": (10, 20)}  # requests per second, burst

COMPLETE, TRUNCATED, FIELDS, ORIGIN, MISMATCH = "완전", "잘림", "필드 누락", "출처 미확인", "재계산 불일치"

NORMAL = {"handover_fe": 5, "permit": 4, "consume_subscribe": 5, "fe_plus_ladder": 17, "flip_tab": 14, "flip_catalog": 14, "loop_api": 45}
REAPPROVAL = {"dedicated": 12, "dedicated_no_retry": 7}
LIMITS = {**{f"N{n}": NORMAL for n in range(1, 7)}, "F": REAPPROVAL, "L1": REAPPROVAL, "L2": REAPPROVAL, "B2": {"dedicated": 0, "b2_requery": 6}}

# The least a row must have seen for its numbers to mean anything.
N_FLOOR = {"REFUSAL": 3, "handover": 3, "permit": 2, "permit_frame": 2, "handover_applied": 2, "rotated": 1}
N_GRAPH = {**N_FLOOR, "FLIP_TAB": 1}
FLOORS = {
    "N1": N_FLOOR, "N2": N_GRAPH, "N3": {**N_GRAPH, "FLIP_CATALOG": 1}, "N4": N_FLOOR, "N5": N_GRAPH, "N6": {**N_GRAPH, "FLIP_CATALOG": 1},
    "F": {"rotation_failed": 4, "SEAL_OPEN": 4, "SEAL_CLOSE": 4, "dedicated": 5, "answer_failed": 1, NO_RETRY: 1, "retry": 1},
    "L1": {"rotation_failed": 2, "SEAL_OPEN": 1, "SEAL_CLOSE": 1, "dedicated": 1, "LEASE": 1, NO_RETRY: 1},
    "L2": {"rotation_failed": 4, "SEAL_OPEN": 3, "SEAL_CLOSE": 3, "dedicated": 3, "LEASE": 2, NO_RETRY: 1},
    "B2": {"rotation_failed": 4, "SEAL_OPEN": 1, "SEAL_CLOSE": 1, "b2": 1, "answer_discarded": 1, "FLIP_TAB": 1, "FLIP_CATALOG": 1, "b2-window": 1},
}

FAMILY = "HANDOVER_FE|DEDICATED|B2_REQUERY|REARM"
# name:type, "?" when null is an answer. id = number or non-empty text; A|B = one of those words.
ORIGINS = {
    "INITIAL": "first:FP|G1I|GRAPH id:id",
    "HANDOVER_FE": "query:int reservation:id",
    "DEDICATED": "query:int attempt:int",
    "B2_REQUERY": "query:int discarded:int",
    "REARM": "query:int demand:id obligation:id root:HANDOVER_FE|DEDICATED|INITIAL|OTHER",
    "K_LADDER": "permit:int ladder:id issue:id attempt:int",
    "FLIP_TAB": "call:id registration:id",
    "FLIP_CATALOG": "call:id registration:id",
    "FOREGROUND_RETURN": "query:int",
    "GENERAL": "",
    "OTHER": "why:str",
    "UNVERIFIED": "why:str",
}
EVENTS = {
    "REFUSAL": "order:id valid:bool cause:WS|REST reason:str grant:id permit:id? send:id?",
    "QUERY": "order:int binding:id? raisedAt:int? intent:str? origin:str reapprovalOnly:bool reservation:id? attempt:int floor:int? "
             "class:INITIAL|" + FAMILY + "|FOREGROUND_RETURN|OTHER|UNVERIFIED source:id?",
    "ANSWER": "query:int result:str startFence:id judgeFence:id? effect:APPLIED|HIDDEN|DISCARDED|FAILED settled:bool",
    "PERMIT": "permit:int key:id counted:bool reads:int",
    "K_SUBSCRIBE": "request:id frame:FIRST|PERMIT|RENEWAL|OTHER generation:id first:bool permit:int before:int after:int received:bool",
    "K_ACK": "request:id accepted:bool handled:bool",
    "LADDER": "ladder:id permit:int? endedAt:int end:str",
    "ROTATION": "rotation:id ok:bool type:str",
    "SEAL_OPEN": "seal:id rotation:id",
    "SEAL_CLOSE": "seal:id rotation:id",
    "STEP": "t2:int? n:int holdUntil:int? holdExpired:bool from:str to:str reason:str",
    "EXPOSURE": "on:bool",
    "LEASE": "request:id expiresAt:int",
    "FLIP": "call:id generation:id registration:id? joined:bool catalog:id? held:bool catalogAt:int? ttl:int? inFlight:id? cold:bool "
            "recovery:bool floor:int? adopted:bool?",
    "FAULT_ON": "fault:str hits:int",
    "FAULT_OFF": "fault:str hits:int",
    "SEGMENT": "name:str start:int end:int",
    "SETTLED": "",
}
LINES = {
    "ID": "v:int run:str key:str candidate:str order:int input:str",
    "SEND": "i:int zone:api|ws key:str start:int end:int? bodyEnd:int? status:int? origin:" + "|".join(ORIGINS) + " ref:obj excess:int rejected:bool",
    "EVENT": "at:int kind:" + "|".join(EVENTS) + " ref:obj",
    "WINDOW": "metric:str max:int",
    "FACT": "name:str value:any",
    "SOURCE": "row:str order:int sha256:str dedicatedQueries:int removedSends:int commonSends:int verdict:obj",
    "DIFF": "row:str k:int i:int zone:api|ws start:int actual:int base:int diff:int",
}


# What a send says about its query, and where the query says the same.
QUERY_REFS = {"HANDOVER_FE": ("reservation", "reservation"), "DEDICATED": ("attempt", "attempt"), "B2_REQUERY": ("discarded", "source")}
# Written once each: a second line of the same name would fill a floor or a window with nothing new.
UNIQUE = {"REFUSAL": "order", "QUERY": "order", "ANSWER": "query", "PERMIT": "permit", "K_SUBSCRIBE": "request", "K_ACK": "request",
          "LADDER": "ladder", "ROTATION": "rotation", "SEAL_OPEN": "seal", "SEAL_CLOSE": "seal", "FLIP": "call"}
UUID = r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"


class Broken(Exception):
    def __init__(self, state, why):
        super().__init__(why)
        self.state = state


def is_int(value):
    return isinstance(value, int) and not isinstance(value, bool)


TYPES = {
    "int": is_int,
    "bool": lambda v: isinstance(v, bool),
    "str": lambda v: isinstance(v, str) and v != "",
    "id": lambda v: is_int(v) or (isinstance(v, str) and v != ""),
    "obj": lambda v: isinstance(v, dict),
    "any": lambda v: True,
}


def unique_json_object(pairs):
    body = dict(pairs)
    if len(body) != len(pairs):
        raise ValueError("JSON 객체 키가 겹침")
    return body


def fields(where, body, spec):
    for item in spec.split():
        name, _, kind = item.partition(":")
        nullable = kind.endswith("?")
        kind = kind.rstrip("?")
        if name not in body:
            raise Broken(FIELDS, f"{where}: {name} 없음")
        value = body[name]
        if value is None and (nullable or kind == "any"):
            continue
        good = TYPES[kind](value) if kind in TYPES else value in kind.split("|")
        if not good:
            raise Broken(FIELDS, f"{where}: {name} 값 {value!r}")


# ---- the same arithmetic as NginxLimitModel, ColdStartBudget and W09Windows, written again

def per_send(sends):
    """[(zone, start)] in order -> [(candidate excess in milli, refused)]; a refused send leaves its zone as it was."""
    state, out = {}, []
    for zone, start in sends:
        rate, burst = ZONES[zone]
        held = state.get(zone)
        candidate = 0 if held is None else max(0, held[0] - rate * (start - held[1]) + 1_000)
        refused = candidate > burst * 1_000
        if not refused:
            state[zone] = (candidate, start)
        out.append((candidate, refused))
    return out


def budget(sends):
    each = per_send([(s["zone"], s["start"]) for s in sends])
    most, refused, place = {"api": 0, "ws": 0}, {"api": [], "ws": []}, Counter()
    for send, (candidate, no) in zip(sends, each):
        zone = send["zone"]
        if no:
            refused[zone].append(place[zone])
        else:
            most[zone] = max(most[zone], candidate)
        place[zone] += 1
    edges = []
    for s in sends:
        if s["zone"] == "api":
            edges += [(s["start"], 1), (max(s["start"] + 1, s["bodyEnd"]), -1)]
    active = peak = 0
    for _, step in sorted(edges):  # an end sorts before a start at the same instant
        active += step
        peak = max(peak, active)
    return {"api": most["api"], "ws": most["ws"], "inFlight": peak, "refused": refused["api"] + refused["ws"],
            "429": sum(s["status"] == 429 for s in sends)}


def within(v):
    return v["api"] <= MAX_EXCESS_MILLI and v["ws"] <= MAX_EXCESS_MILLI and v["inFlight"] <= MAX_API_IN_FLIGHT and not v["refused"] and v["429"] == 0


def window(times):
    return max((sum(s <= t < s + SPAN for t in times) for s in times), default=0)


def window_inside(times, start, end):
    last = end - SPAN
    if last < start:
        return None
    return max(sum(s <= t < s + SPAN for t in times) for s in [t for t in times if start <= t <= last] + [last])


def is_dedicated(query):
    return query["origin"] == "SCHEDULED" and query["reapprovalOnly"]


def is_return(query):
    return (query["origin"], query["intent"], query["raisedAt"]) == ("FOREGROUND_RETURN", "IF_STALE", None) and not query["reapprovalOnly"]


def send_query_ids(send):
    ref = send["ref"]
    query = ref.get("query")
    return (query, ref["id"]) if ref.get("first") == "FP" else (query,)


def consumes(subscribe):
    return subscribe["frame"] in ("FIRST", "PERMIT") and subscribe["before"] < subscribe["permit"] == subscribe["after"]


def in_loop(send):
    return (send["origin"] in ("HANDOVER_FE", "DEDICATED", "B2_REQUERY", "K_LADDER", "FLIP_TAB", "FLIP_CATALOG")
            or send["origin"] == "REARM" and send["ref"]["root"] in ("HANDOVER_FE", "DEDICATED"))


def windows(sends, events):
    def started(*origins):
        return [s["start"] for s in sends if s["origin"] in origins]

    def seen(kind, match):
        return [e["at"] for e in events if e["kind"] == kind and match(e["ref"])]

    subscribes = [e for e in events if e["kind"] == "K_SUBSCRIBE"]
    first = next((n for n, e in enumerate(subscribes) if e["ref"]["frame"] == "FIRST" and e["ref"]["first"]), -1)
    dedicated = seen("QUERY", is_dedicated)
    out = {
        "handover_fe": window(seen("QUERY", lambda q: q["class"] == "HANDOVER_FE")),
        "permit": window(seen("PERMIT", lambda p: p["counted"])),
        "consume_subscribe": window([e["at"] for n, e in enumerate(subscribes) if n == first or consumes(e["ref"])]),
        "fe_plus_ladder": window(started("HANDOVER_FE", "K_LADDER")),
        "flip_tab": window(started("FLIP_TAB")),
        "flip_catalog": window(started("FLIP_CATALOG")),
        "loop_api": window([s["start"] for s in sends if in_loop(s)]),
        "dedicated": window(dedicated),
        "b2_requery": window(seen("QUERY", lambda q: q["class"] == "B2_REQUERY")),
        "handover_fe_http": window(started("HANDOVER_FE")),
    }
    quiet = [window_inside(dedicated, e["ref"]["start"], e["ref"]["end"]) for e in events if e["kind"] == "SEGMENT" and e["ref"]["name"] == NO_RETRY]
    quiet = [most for most in quiet if most is not None]
    if quiet:
        out["dedicated_no_retry"] = max(quiet)
    return out


def b2_limit_applies(events):
    """The limit of 6 holds only while no next handover starts before a requery is answered and no answer of one fails into another
    scheduled try of the same demand. The row is settled, so a requery has one answer after it."""
    def demand(query):
        return query["binding"], query["raisedAt"], query["intent"]

    queries, answers, applies = {}, {}, True
    for place, event in enumerate(sorted(events, key=lambda e: e["at"])):  # stable: one instant keeps the written order
        if event["kind"] == "QUERY":
            queries[event["ref"]["order"]] = place, event["ref"]
        elif event["kind"] == "ANSWER":
            answers[event["ref"]["query"]] = place, event["ref"]
    for place, query in queries.values():
        if query["class"] != "B2_REQUERY":
            continue
        begun, original = queries.get(query["source"], (place, None))
        if begun >= place:
            raise Broken(MISMATCH, f"QUERY {query['order']}: 폐기된 원 조회 {query['source']}가 앞에 없음")
        discarded_at, discarded = answers.get(query["source"], (-1, None))
        if (
            original["class"] != "HANDOVER_FE"
            or None in demand(query)
            or demand(original) != demand(query)
            or original["reapprovalOnly"] != query["reapprovalOnly"]
            or not begun < discarded_at < place
            or discarded["effect"] != "DISCARDED"
            or discarded["settled"]
            or discarded["judgeFence"] is None
            or discarded["startFence"] == discarded["judgeFence"]
        ):
            raise Broken(MISMATCH, f"QUERY {query['order']}: answer_discarded 원 인계의 같은 의무와 fence 폐기 불일치")
        ended, answer = answers.get(query["order"], (-1, None))
        if ended <= place:
            raise Broken(MISMATCH, f"QUERY {query['order']}: 재조회의 답이 뒤에 없음")
        again = [q for at, q in queries.values() if at > ended and q["origin"] == "SCHEDULED" and q["attempt"] > query["attempt"] and demand(q) == demand(query)]
        if any(begun < at < ended and q["class"] == "HANDOVER_FE" for at, q in queries.values()) or answer["effect"] == "FAILED" and again:
            applies = False
    return applies


# ---- one row

class Row:
    """What one W09 testcase printed, read back. state is the evidence's; problems also hold limits, floors and identity."""

    def __init__(self, label, runs):
        self.label, self.id = label, label[len(PREFIX):]
        self.state, self.problems = COMPLETE, []
        self.body = {kind: [] for kind in ("ID", "SEND", "EVENT", "RECEIVED", "WINDOW", "FACT", "SOURCE", "DIFF")}
        self.sha256 = self.budget = self.windows = None
        self.timelines = []
        self.b2_premise = True
        self.passed = len(runs) == 1 and not any(runs[0][1].find(kind) is not None for kind in ("failure", "error", "skipped"))
        if not self.passed:
            self.problems.append("시험이 정확히 한 번 통과하지 않음")
        try:
            out = "\n".join(case.findtext("system-out") or "" for _, case in runs)
            marker = f"CUT-C02 {label} timeline: "
            printed = out.split("\n")
            self.timelines = [line[len(marker):] for line in printed if line.startswith(marker)]
            places = [n for n, line in enumerate(printed) if line.startswith("W09 ")]
            if places and places[-1] - places[0] + 1 != len(places):
                raise Broken(TRUNCATED, "W09 줄이 이어져 있지 않음")
            self.read([printed[n] for n in places])
            self.check_fields()
            verdict_prefix = f"CUT-C02 {label} verdict:"
            verdicts = [line for line in printed if line.startswith(verdict_prefix)]
            if len(verdicts) != 1:
                raise Broken(TRUNCATED, f"verdict 줄 {len(verdicts)}개")
            verdict = VERDICT.fullmatch(verdicts[0])
            if verdict is None:
                raise Broken(FIELDS, "verdict 줄 형식이 다름")
            try:
                self.written = parse_w09_verdict(verdict.group(2))
            except ValueError as invalid:
                raise Broken(FIELDS, str(invalid)) from None
            if self.id != "BASE":
                self.recompute()
        except Broken as broken:
            self.fail(broken.state, str(broken))

    def fail(self, state, why):
        if self.state == COMPLETE:
            self.state = state
        self.problems.append(why)

    @property
    def ok(self):
        return self.state == COMPLETE and not self.problems

    def read(self, lines):
        head = f"W09 {self.label} "
        if any(not line.startswith(head) for line in lines):
            raise Broken(TRUNCATED, "다른 행의 기록이 섞임")
        parts = [line[len(head):].partition(" ") for line in lines]
        if not parts or parts[-1][0] != "END" or sum(kind == "END" for kind, _, _ in parts) != 1:
            raise Broken(TRUNCATED, "END가 마지막에 한 번 있지 않음")
        try:
            end = json.loads(parts[-1][2], object_pairs_hook=unique_json_object)
            counts, sha256 = end["counts"], end["sha256"]
        except (ValueError, KeyError, TypeError):
            raise Broken(TRUNCATED, "END를 읽을 수 없음") from None
        if not isinstance(counts, dict) or not all(map(is_int, counts.values())) or counts != dict(Counter(kind for kind, _, _ in parts[:-1])):
            raise Broken(TRUNCATED, "END의 줄 수와 다름")
        if sha256 != hashlib.sha256("".join(line + "\n" for line in lines[:-1]).encode()).hexdigest():
            raise Broken(TRUNCATED, "END의 해시와 다름")
        if parts[0][0] != "ID":
            raise Broken(FIELDS, "첫 줄이 ID가 아님")
        self.sha256 = sha256
        for kind, _, text in parts[:-1]:
            if kind not in self.body:
                raise Broken(FIELDS, f"모르는 종류 {kind}")
            try:
                body = json.loads(text, object_pairs_hook=unique_json_object)
            except ValueError:
                raise Broken(FIELDS, f"{kind}: JSON을 읽을 수 없거나 키가 겹침") from None
            if not isinstance(body, dict):
                raise Broken(FIELDS, f"{kind}: JSON 객체가 아님")
            self.body[kind].append(body)

    def check_fields(self):
        for kind, spec in LINES.items():
            for body in self.body[kind]:
                fields(kind, body, spec)
        need = ("ID", "SOURCE") if self.id == "BASE" else ("ID", "RECEIVED")
        if any(not self.body[kind] for kind in need) or len(self.body["ID"]) != 1 or len(self.body["RECEIVED"]) > 1:
            raise Broken(FIELDS, "필수 줄이 없거나 겹침")
        foreign = {"SEND", "EVENT", "RECEIVED", "WINDOW", "FACT"} if self.id == "BASE" else {"SOURCE", "DIFF"}
        if any(self.body[kind] for kind in foreign):
            raise Broken(FIELDS, "이 행에 없는 줄 종류")
        for received in self.body["RECEIVED"]:
            if not all(map(is_int, received.values())):
                raise Broken(FIELDS, "RECEIVED: 수신 횟수가 정수가 아님")
        for source in self.body["SOURCE"]:
            verdict = source["verdict"]
            fields("SOURCE verdict", verdict, "api:int ws:int inFlight:int 429:int")
            refused = verdict.get("refused")
            if not isinstance(refused, list) or not all(map(is_int, refused)):
                raise Broken(FIELDS, "SOURCE verdict: refused가 정수 목록이 아님")
        identity = self.body["ID"][0]
        if identity["v"] != 1 or identity["input"] != self.id or not re.fullmatch(UUID, identity["run"]):
            raise Broken(FIELDS, "ID의 판, 입력 이름 또는 run의 꼴이 다름")
        for send in self.body["SEND"]:
            ref, where = send["ref"], f"SEND {send['i']} {send['origin']}"
            fields(where, ref, ORIGINS[send["origin"]])
            if send["origin"] == "GENERAL":
                if ("topic" in ref) == ("generation" in ref):
                    raise Broken(FIELDS, f"{where}: topic과 generation 중 하나만 있어야 함")
                fields(where, ref, "topic:str" if "topic" in ref else "generation:id")
            if "replay" in ref and not (is_int(ref["replay"]) and ref["replay"] > 0):
                raise Broken(FIELDS, f"{where}: replay 값 {ref['replay']!r}")
            if send["end"] is None or send["bodyEnd"] is None:
                raise Broken(FIELDS, f"{where}: 끝나지 않은 교환")
            if not 0 <= send["start"] <= send["end"] <= send["bodyEnd"]:
                raise Broken(MISMATCH, f"{where}: 시작·머리·본문 끝의 순서가 다름")
        for event in self.body["EVENT"]:
            ref = event["ref"]
            fields(f"EVENT {event['kind']}", ref, EVENTS[event["kind"]])
            if event["kind"] == "QUERY" and ref["class"] in ("HANDOVER_FE", "B2_REQUERY") and ref["source"] is None:
                raise Broken(FIELDS, f"QUERY {ref['order']}: 원 사건 없음")
            if event["kind"] == "QUERY" and ref["class"] == "HANDOVER_FE" and ref["reservation"] is None:
                raise Broken(FIELDS, f"QUERY {ref['order']}: 거절 예약 없음")

    def events(self, kind):
        return [e["ref"] for e in self.body["EVENT"] if e["kind"] == kind]

    def recompute(self):
        sends, events = self.body["SEND"], self.body["EVENT"]
        queries = {q["order"]: q for q in self.events("QUERY")}
        unknown = [f"SEND {s['i']} {s['key']}: {s['ref']['why']}" for s in sends if s["origin"] == "UNVERIFIED"]
        unknown += [f"QUERY {n}" for n, q in queries.items() if q["class"] == "UNVERIFIED"]
        if unknown:
            raise Broken(ORIGIN, "출처 미확인: " + "; ".join(unknown))

        def same(what, written, here):
            if written != here:
                self.fail(MISMATCH, f"{what}: 기록 {written} / 재계산 {here}")

        same("SEND 번호", [s["i"] for s in sends], list(range(len(sends))))
        if any(a["start"] > b["start"] for a, b in zip(sends, sends[1:])):
            raise Broken(MISMATCH, "SEND가 시작 순서가 아님")
        for send, (candidate, refused) in zip(sends, per_send([(s["zone"], s["start"]) for s in sends])):
            same(f"SEND {send['i']} excess", (send["excess"], send["rejected"]), (candidate, refused))
        self.budget = budget(sends)
        same("verdict", self.written, self.budget)
        same("서버 수신", self.body["RECEIVED"][0], dict(Counter(s["key"] for s in sends)))
        self.windows = windows(sends, events)
        same("WINDOW", sorted((w["metric"], w["max"]) for w in self.body["WINDOW"]), sorted(self.windows.items()))

        for kind, name in UNIQUE.items():
            named = [ref[name] for ref in self.events(kind)]
            same(f"{kind}의 {name} 겹침", len(named), len(set(named)))

        # A send names the thing it came from; that thing has to be in the record too, and say the same of itself.
        ladders, calls, attempts = {e["ladder"]: e for e in self.events("LADDER")}, {e["call"]: e for e in self.events("FLIP")}, Counter()
        refused = {r["order"] for r in self.events("REFUSAL") if r["valid"]}
        for send in sends:
            origin, ref, where = send["origin"], send["ref"], f"SEND {send['i']}의"
            if origin in (*FAMILY.split("|"), "FOREGROUND_RETURN"):
                query = queries.get(ref["query"], {})
                same(f"{where} 조회 분류", origin, query.get("class"))
                if origin in QUERY_REFS:
                    mine, its = QUERY_REFS[origin]
                    same(f"{where} {mine}", ref[mine], query.get(its))
            elif origin == "INITIAL" and ref["first"] == "G1I":
                attempts[("INITIAL", "G1I")] += 1
            elif origin == "K_LADDER":
                attempts[ref["ladder"]] += 1
                same(f"{where} 사다리 p", ref["permit"], ladders.get(ref["ladder"], {}).get("permit"))
            elif origin in ("FLIP_TAB", "FLIP_CATALOG"):
                call = calls.get(ref["call"], {})
                same(f"{where} flip 등록", ref["registration"], call.get("registration" if origin == "FLIP_TAB" else "catalog"))
                if origin == "FLIP_TAB":
                    same(f"{where} flip 합류", False, call.get("joined"))
        for number, query in queries.items():
            same(f"QUERY {number}의 전용 분류", query["class"] == "DEDICATED", is_dedicated(query))
            same(f"QUERY {number}의 복귀 분류", query["class"] == "FOREGROUND_RETURN", is_return(query))
            if is_return(query):
                same(f"QUERY {number}의 복귀 송신", {("api", "/api/entitlements", "FOREGROUND_RETURN")},
                     {(s["zone"], s["key"], s["origin"]) for s in sends if number in send_query_ids(s)})
            if query["class"] == "HANDOVER_FE":
                same(f"QUERY {number}의 원 거절", (query["source"], True), (query["reservation"], query["reservation"] in refused))

        self.bind(sends, events, queries)
        self.judge(attempts, queries)

    def bind(self, sends, events, queries):
        """What one line names has to be in the record too, before it or after it as it happened. The windows see only the busiest
        minute: lines from before it can be gone and every figure still agree with what is left."""
        ordered = sorted(events, key=lambda e: e["at"])  # stable: one instant keeps the written order
        place = {(e["kind"], e["ref"][UNIQUE[e["kind"]]]): n for n, e in enumerate(ordered) if e["kind"] in UNIQUE}
        asked = {number for send in sends for number in send_query_ids(send)}
        reads = {s["ref"].get("issue") for s in sends} | {s["ref"]["id"] for s in sends if s["ref"].get("first") == "G1I"}
        handed = {q["reservation"]: place["QUERY", n] for n, q in queries.items() if q["class"] == "HANDOVER_FE"}
        turned = {r["rotation"]: r["ok"] for r in self.events("ROTATION")}
        opening = {s["ref"]["id"] for s in sends if s["ref"].get("first") == "G1I"}
        permits = {p["permit"]: p["reads"] for p in self.events("PERMIT")}
        subscribes = self.events("K_SUBSCRIBE")
        flips = {(s["origin"], s["ref"]["call"]) for s in sends if s["origin"] in ("FLIP_TAB", "FLIP_CATALOG")}

        def asked_for(permit):
            own = {ladder["ladder"] for ladder in self.events("LADDER") if ladder["permit"] == permit}
            return {s["ref"]["issue"] for s in sends if s["origin"] == "K_LADDER" and s["ref"]["ladder"] in own} | (opening if opening & own else set())

        def need(what, there):
            if not there:
                self.fail(MISMATCH, f"{what} 없음")

        def before(kind, name, n):
            return place.get((kind, name), n) < n

        for first in ("FP", "G1I"):
            need(f"준비의 {first} 송신", any(s["ref"].get("first") == first for s in sends))
        for n, event in enumerate(ordered):
            kind, ref = event["kind"], event["ref"]
            if kind == "QUERY":
                need(f"QUERY {ref['order']}의 송신", ref["order"] in asked)
                need(f"QUERY {ref['order']}의 뒤선 답", place.get(("ANSWER", ref["order"]), -1) > n)
            elif kind == "ANSWER":
                need(f"ANSWER {ref['query']}의 앞선 조회", before("QUERY", ref["query"], n))
            elif kind == "REFUSAL":
                need(f"REFUSAL {ref['order']}의 원 송신", before("K_SUBSCRIBE", ref["send"], n) if ref["cause"] == "WS" else ref["send"] in reads)
                need(f"REFUSAL {ref['order']}의 뒤선 인계 조회", not ref["valid"] or handed.get(ref["order"], -1) > n)
            elif kind == "PERMIT":
                need(f"PERMIT {ref['permit']}의 사다리에서 서버가 받은 송신 {ref['reads']}건", len(asked_for(ref["permit"])) >= ref["reads"])
            elif kind == "K_SUBSCRIBE":
                need(f"K_SUBSCRIBE {ref['request']}의 앞선 허가 {ref['permit']}", before("PERMIT", ref["permit"], n))
                need(f"K_SUBSCRIBE {ref['request']}의 연결 송신", any(s["ref"].get("generation") == ref["generation"] for s in sends))
            elif kind == "FLIP":
                need(f"FLIP {ref['call']}의 탭 송신", ref["registration"] is None or ref["joined"] or ("FLIP_TAB", ref["call"]) in flips)
                need(f"FLIP {ref['call']}의 목록 송신", ref["catalog"] is None or ("FLIP_CATALOG", ref["call"]) in flips)
            elif kind == "LADDER" and ref["permit"] is not None:
                need(f"LADDER {ref['ladder']}의 앞선 허가 {ref['permit']}", before("PERMIT", ref["permit"], n))
            elif kind in ("SEAL_OPEN", "SEAL_CLOSE"):
                landed = kind == "SEAL_CLOSE"
                need(f"{kind} {ref['seal']}의 앞선 회전 {ref['rotation']}", before("ROTATION", ref["rotation"], n) and turned[ref["rotation"]] == landed)
                need(f"{kind} {ref['seal']}의 앞선 봉인", not landed or before("SEAL_OPEN", ref["seal"], n))
                need(f"{kind} {ref['seal']}의 뒤선 해제", landed or place.get(("SEAL_CLOSE", ref["seal"]), -1) > n)
        for name, there in (("permits-issued-count", len(permits)), ("krx-subscribes-count", len(subscribes))):
            counted = [fact["value"] for fact in self.body["FACT"] if fact["name"] == name]
            need(f"{name} {counted}과 같은 수의 사건({there})", len(counted) == 1 and is_int(counted[0]) and counted[0] == there)
        need("구독 송신과 ACK의 일대일 대응", Counter(s["request"] for s in subscribes) == Counter(a["request"] for a in self.events("K_ACK")))
        if self.id in ("L1", "L2"):
            used = [fact["value"] for fact in self.body["FACT"] if fact["name"] == "permits-used"]
            need(f"서버까지 간 필수 허가 {used}", len(used) == 1 and isinstance(used[0], list) and used[0] and all(
                is_int(p) and permits.get(p, 0) > 0 and sum(s["permit"] == p and consumes(s) for s in subscribes) == 1 for p in used[0]))
        if self.id == "L1":
            for seal in self.events("SEAL_CLOSE"):
                opened, closed = place.get(("SEAL_OPEN", seal["seal"]), -1), place["SEAL_CLOSE", seal["seal"]]
                issued = [e["ref"]["permit"] for e in ordered[opened + 1:closed] if e["kind"] == "PERMIT"]
                spent = [(n > closed, e["ref"]["permit"]) for n, e in enumerate(ordered) if n > opened and e["kind"] == "K_SUBSCRIBE" and consumes(e["ref"])]
                need(f"봉인 {seal['seal']} 중 발급되어 해제 뒤 처음 소비된 허가 하나(발급 {issued}, 소비 {spent[:1]})",
                     len(issued) == 1 and spent[:1] == [(True, issued[0])])
        if self.id == "B2":
            closed = [e["at"] for e in events if e["kind"] == "SEAL_CLOSE"]
            need("해제에서 시작한 b2-window", [(s["start"], s["end"]) for s in self.events("SEGMENT") if s["name"] == "b2-window"]
                 == [(at + 100, at + 100 + SPAN) for at in closed[:1]])

    def judge(self, attempts, queries):
        for ladder, tried in attempts.items():
            if tried > MAX_LADDER_ATTEMPTS:
                self.problems.append(f"사다리 {ladder}: 물리 시도 {tried} > {MAX_LADDER_ATTEMPTS}")
        if not within(self.budget):
            self.problems.append(f"전체 예산 초과: {self.budget}")
        self.b2_premise = b2_limit_applies(self.body["EVENT"])
        for metric, limit in self.limits().items():
            if metric not in self.windows:
                self.problems.append(f"{metric}: 60초 구간이 없음")
            elif self.windows[metric] > limit:
                self.problems.append(f"{metric}: {self.windows[metric]} > {limit}")
        floors, seen = FLOORS[self.id], self.counted(queries)
        for what, least in floors.items():
            if seen[what] < least:
                self.fail(MISMATCH, f"사건 하한 {what}: {seen[what]} < {least}")
        if seen["SETTLED"] != 1:
            self.fail(MISMATCH, f"SETTLED {seen['SETTLED']}개")
        if self.id == "F" and seen["SETTLED"] == 1:
            self.check_f_retry()
        if self.id in ("L1", "L2") and seen["SETTLED"] == 1:
            settled_at = next(e["at"] for e in self.body["EVENT"] if e["kind"] == "SETTLED")
            bounds = [
                (s["start"], s["end"])
                for s in self.events("SEGMENT")
                if s["name"] == NO_RETRY
            ]
            if bounds != [(0, settled_at)]:
                self.fail(MISMATCH, f"{NO_RETRY}: 행 전체 [0, {settled_at})와 다름")
            if any(
                e["kind"] == "QUERY" and is_dedicated(e["ref"]) and not 0 <= e["at"] < settled_at
                for e in self.body["EVENT"]
            ):
                self.fail(MISMATCH, f"{NO_RETRY}: 행 전체 [0, {settled_at}) 밖의 전용 조회")
            if (
                any(not 0 <= e["at"] <= settled_at for e in self.body["EVENT"])
                or any(s["bodyEnd"] > settled_at for s in self.body["SEND"])
            ):
                self.fail(MISMATCH, f"{NO_RETRY}: 정산 범위 밖의 사건 또는 미완료 교환")

    def check_f_retry(self):
        events = self.body["EVENT"]
        dedicated = [e for e in events if e["kind"] == "QUERY" and is_dedicated(e["ref"])]
        failures = {
            e["ref"]["query"]: e["at"]
            for e in events
            if e["kind"] == "ANSWER" and e["ref"]["effect"] == "FAILED"
        }
        failed = [e for e in dedicated if e["ref"]["order"] in failures]
        if len(failed) != 1:
            self.fail(MISMATCH, "F: 적용 실패한 전용 조회가 한 건이어야 함")
            return

        failed_query = failed[0]
        original = failed_query["ref"]
        failed_at = failures[original["order"]]
        quiet = [s for s in self.events("SEGMENT") if s["name"] == NO_RETRY]
        retry = [s for s in self.events("SEGMENT") if s["name"] == "retry"]
        if len(quiet) != 1 or len(retry) != 1:
            self.fail(MISMATCH, "F: r1-no-retry와 retry 구간이 각각 하나여야 함")
            return

        start, end = quiet[0]["start"], quiet[0]["end"]
        retry_start, retry_end = retry[0]["start"], retry[0]["end"]
        first_refusal = min(
            (e["at"] for e in events if e["kind"] == "REFUSAL" and e["ref"]["valid"]),
            default=None,
        )
        settled = next(e["at"] for e in events if e["kind"] == "SETTLED")
        failed_start = failed_query["at"]
        if (
            start != first_refusal
            or end - start < SPAN
            or not 0 <= start < end <= failed_start <= failed_at < retry_end <= settled
            or not end <= retry_start < retry_end
            or any(end <= e["at"] < failed_start for e in dedicated)
        ):
            self.fail(MISMATCH, "F: 재시도 없는 구간과 적용 실패 구간이 원 사건과 다름")

        sent = {s["ref"]["query"] for s in self.body["SEND"] if s["origin"] == "DEDICATED"}
        demand_keys = ("binding", "raisedAt", "intent", "reapprovalOnly")
        if original["attempt"] != 1 or not any(
            max(failed_at, retry_start) <= e["at"] < retry_end
            and e["at"] > failed_start
            and e["ref"]["attempt"] == 2
            and e["ref"]["order"] in sent
            and all(e["ref"][key] == original[key] for key in demand_keys)
            for e in dedicated
        ):
            self.fail(MISMATCH, "F: 적용 실패 뒤 동일 의무의 전용 재시도 송신이 없음")

    def limits(self):
        limits = dict(LIMITS.get(self.id, {}))
        if not self.b2_premise:
            limits.pop("b2_requery", None)
        return limits

    def counted(self, queries):
        seen = Counter(e["kind"] for e in self.body["EVENT"])
        seen["REFUSAL"] = sum(r["valid"] for r in self.events("REFUSAL"))
        seen.update(Counter(s["origin"] for s in self.body["SEND"] if s["origin"].startswith("FLIP_")))
        segments = Counter(s["name"] for s in self.events("SEGMENT"))
        for name in (NO_RETRY, "retry", "b2-window"):
            seen[name] = segments[name]
        classes = Counter(q["class"] for q in queries.values())
        seen["handover"], seen["dedicated"], seen["b2"] = classes["HANDOVER_FE"], classes["DEDICATED"], classes["B2_REQUERY"]
        seen["permit"] = sum(p["counted"] for p in self.events("PERMIT"))
        seen["permit_frame"] = sum(s["frame"] == "PERMIT" and consumes(s) for s in self.events("K_SUBSCRIBE"))
        seen["rotated"] = sum(r["ok"] for r in self.events("ROTATION"))
        seen["rotation_failed"] = sum(not r["ok"] for r in self.events("ROTATION"))
        dropped = {q["source"] for q in queries.values() if q["class"] == "B2_REQUERY"}
        for answer in self.events("ANSWER"):
            asked = queries.get(answer["query"], {}).get("class")
            seen["handover_applied"] += answer["effect"] == "APPLIED" and asked == "HANDOVER_FE"
            seen["answer_failed"] += answer["effect"] == "FAILED" and asked == "DEDICATED"
            seen["answer_discarded"] += answer["effect"] == "DISCARDED" and answer["query"] in dropped
        return seen


# ---- BASE and the bundle

def worst(budgets):
    return {**{key: max(b[key] for b in budgets) for key in ("api", "ws", "inFlight", "429")}, "refused": max((b["refused"] for b in budgets), key=len)}


def check_base(base, rows):
    """Rebuilds BASE from its four source rows. Returns the greatest difference per source."""
    def same(what, written, here):
        if written != here:
            base.fail(MISMATCH, f"{what}: 기록 {written} / 재계산 {here}")

    mine, greatest = base.body["ID"][0], {}
    if [s["row"] for s in base.body["SOURCE"]] != SOURCES:
        raise Broken(FIELDS, "SOURCE가 F·L1·L2·B2 네 줄이 아님")
    if any(d["row"] not in SOURCES for d in base.body["DIFF"]):
        raise Broken(FIELDS, "모르는 행의 DIFF")
    for source in base.body["SOURCE"]:
        label = source["row"]
        row = rows.get(label)
        if row is None or not row.ok:
            base.fail(MISMATCH, f"{label}: 원 행이 한 번 통과한 문제없는 기록이 아님")
            continue
        theirs, sends = row.body["ID"][0], row.body["SEND"]
        same(f"{label} 실행 신원", [mine[k] for k in ("run", "key", "candidate")], [theirs[k] for k in ("run", "key", "candidate")])
        same(f"{label} 순번", source["order"], theirs["order"])
        if not theirs["order"] < mine["order"]:
            base.fail(MISMATCH, f"{label}: 순번 {theirs['order']}이 BASE의 {mine['order']}보다 앞서지 않음")
        same(f"{label} 해시", source["sha256"], row.sha256)
        common = [s for s in sends if s["origin"] != "DEDICATED"]
        same(f"{label} 수", [source[k] for k in ("dedicatedQueries", "removedSends", "commonSends")],
             [sum(is_dedicated(q) for q in row.events("QUERY")), len(sends) - len(common), len(common)])
        same(f"{label} verdict", source["verdict"], row.budget)
        without, place, here = per_send([(s["zone"], s["start"]) for s in common]), Counter(), []
        for send, (excess, _) in zip(common, without):
            here.append({"row": label, "k": place[send["zone"]], "i": send["i"], "zone": send["zone"], "start": send["start"],
                         "actual": send["excess"], "base": excess, "diff": send["excess"] - excess})
            place[send["zone"]] += 1
        written = [d for d in base.body["DIFF"] if d["row"] == label]
        if written != here:
            at = next((n for n, (a, b) in enumerate(zip(written, here)) if a != b), min(len(written), len(here)))
            base.fail(MISMATCH, f"{label} DIFF: {len(written)}줄 / 재계산 {len(here)}줄, 처음 다른 곳 {at}")
        diffs = [d["diff"] for d in here]
        if any(d < 0 for d in diffs) or label.endswith("-B2") and (any(diffs) or len(common) != len(sends)):
            base.problems.append(f"{label}: 기준열과의 차이가 계약과 다름")
        greatest[label] = max(diffs, default=0)
    same("BASE timeline", base.timelines, [" ".join(source["sha256"] for source in base.body["SOURCE"])])
    if len(greatest) == len(SOURCES):
        base.budget = worst([rows[label].budget for label in SOURCES])
        same("verdict", base.written, base.budget)
        if not within(base.budget):
            base.problems.append(f"전체 예산 초과: {base.budget}")
    return greatest


def check_identity(rows, sha, run):
    """CI: every record names this candidate and this run. Equal words are not enough, LOCAL equals LOCAL too."""
    exact = re.fullmatch(r"[0-9a-f]{40}", sha or "") and re.fullmatch(r"\d+-\d+-final", run or "")
    for row in rows.values():
        if not exact:
            row.problems.append("신원: --sha는 40자리 소문자 SHA, --run은 <run_id>-<run_attempt>-final이어야 함")
        elif row.body["ID"] and (row.body["ID"][0].get("candidate"), str(row.body["ID"][0].get("key")) + "-final") != (sha, run):
            row.problems.append(f"신원: candidate {row.body['ID'][0].get('candidate')} / key {row.body['ID'][0].get('key')}가 실행과 다름")
    jvms = set()
    for label in SOURCES + [BASE]:
        row = rows.get(label)
        if row is None or not row.body["ID"]:
            continue
        value = row.body["ID"][0].get("run")
        if isinstance(value, str) and re.fullmatch(UUID, value):
            jvms.add(value)
    if len(jvms) > 1:
        for label in SOURCES + [BASE]:
            if label in rows:
                rows[label].problems.append("신원: F·L1·L2·B2·BASE가 한 JVM에서 돌지 않음")


def read_rows(labels, runs):
    by_label = {}
    for name, found in runs.items():
        by_label.setdefault(label_of(name), []).extend(found)
    return {label: Row(label, by_label.get(label, [])) for label in labels}


def finish(rows):
    """BASE needs its sources; the greatest difference per source goes to the table."""
    base = rows.get(BASE)
    if base is None or base.state != COMPLETE:
        return {}
    try:
        return check_base(base, rows)
    except Broken as broken:
        base.fail(broken.state, str(broken))
        return {}


def show(row, greatest):
    if row.windows is None:
        metrics = "—"
    else:
        limits = row.limits()
        metrics = " / ".join(f"{m} {v}" + (f"≤{limits[m]}" + ("" if v <= limits[m] else " 초과") if m in limits else "") for m, v in row.windows.items())
        if row.id == "B2" and not row.b2_premise:
            metrics += " (b2_requery 상한의 전제가 깨져 전체 예산으로만 판정)"
    margin = "—"
    if row.budget is not None:
        left = MAX_EXCESS_MILLI - max(row.budget["api"], row.budget["ws"])
        margin = f"{left}" + (" ⚠ 1,000 미만" if left < NARROW_MILLI else "")
    difference = f"{greatest[row.label]}" if row.label in greatest else "—"
    kinds = Counter(e["kind"] for e in row.body["EVENT"] if isinstance(e.get("kind"), str))
    events = ", ".join(f"{k} {n}" for k, n in sorted(kinds.items())) or "—"
    return f"| {row.label} | {metrics} | {margin} | {difference} | {events} | {row.state}{'' if row.ok or row.state != COMPLETE else ' (문제 있음)'} |"


def render(rows, greatest):
    lines = ["| W09 행 | 60초 창 최댓값과 합격선 | 예산 여유(milli) | 기준열 대비 최대 차이 | 사건 | 증거 상태 |", "|---|---|---|---|---|---|"]
    lines += [show(row, greatest) for row in rows.values()]
    found = [f"- {row.label}: {problem}" for row in rows.values() for problem in row.problems]
    return lines + (["", "W09 증거 문제:"] + found if found else [])


def evaluate(names, runs, sha, run):
    """For the bundle's table: (how many W09 rows are not proved, the lines to add below it)."""
    rows = read_rows([label_of(name) for name in names if label_of(name).startswith(PREFIX)], runs)
    check_identity(rows, sha, run)  # first: a source of another run is no source
    greatest = finish(rows)
    return sum(not row.ok for row in rows.values()), render(rows, greatest)


def main(argv):
    if len(argv) != 4 or argv[2] != "--row" or not argv[3].startswith(PREFIX):
        print(__doc__.strip().splitlines()[2], file=sys.stderr)
        return 2
    label = argv[3]
    rows = read_rows(SOURCES + [BASE] if label == BASE else [label], read_cases(argv[1], CLS))
    greatest = finish(rows)
    print("개발 확인 — 묶음 판정 아님")
    print("\n".join(render(rows, greatest)))
    return 0 if all(row.ok for row in rows.values()) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
