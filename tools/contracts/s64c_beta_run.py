#!/usr/bin/env python3
"""S64c beta manual runner. Each command owns new evidence files only; never cleans outputs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import time

TASKS = {
    "original": ("testC02MeasurementBetaOriginal", "c02_measurement_cases.json", 900),
    "final": ("testC02MeasurementBetaFinal", "c02_measurement_cases.beta_final.json", 9000),
}
SOURCE_ROOTS = ("app/src/main", "app/src/test", "app/build.gradle.kts", "build.gradle.kts",
                "settings.gradle.kts", "gradle", "gradle.properties", "gradlew",
                "tools/contracts", ".github/workflows/c02-beta-measurement.yml")
L1_COPY = Path("tools/contracts/s64c_beta_l1_manifest.h_s1048.r1.txt")


def now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def create(path, value):
    safe_parents(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8") as handle:
        handle.write(value)


def dump(path, value):
    create(path, json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def git(*args):
    return subprocess.check_output(["git", "--no-optional-locks", *args], text=True).strip()


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def manifest():
    paths = []
    for name in SOURCE_ROOTS:
        path = Path(name)
        if path.is_symlink():
            raise RuntimeError("source symlink: " + name)
        if path.is_file():
            paths.append(path)
        elif path.is_dir():
            for item in sorted(path.rglob("*")):
                if item.is_symlink():
                    raise RuntimeError("source symlink: " + str(item))
                if item.is_file():
                    paths.append(item)
    return {str(path): digest(path) for path in sorted(set(paths))}


def root_path():
    key = os.environ["S64C_RUN_KEY"]
    parts = key.split("-")
    if len(parts) != 2 or not all(p.isdecimal() for p in parts):
        raise RuntimeError("RUN_KEY must be run_id-run_attempt")
    return Path("evidence/c02-beta") / key


def outputs(side):
    name = "c02MeasurementBeta" + side.title()
    return [Path("app/build/test-results") / name,
            Path("app/build/reports/tests") / name,
            Path("app/build/test-results-binary") / name]


def safe_parents(path):
    for parent in path.parents:
        if parent.is_symlink():
            raise RuntimeError("symlink_parent: " + str(parent))


def absent(path):
    safe_parents(path)
    if path.exists() or path.is_symlink():
        raise RuntimeError("path_exists: " + str(path))


def context(root):
    return json.loads((root / "inputs/context.json").read_text())


def integrity(root):
    ctx = context(root)
    return (ctx["candidate"] == git("rev-parse", "HEAD") == ctx["execution"] and
            ctx["tree"] == git("rev-parse", "HEAD^{tree}") and
            ctx["manifest"] == manifest() and
            not git("diff", "--name-only", "HEAD"))


def prepare(root):
    absent(root)
    for side in TASKS:
        for path in outputs(side):
            absent(path)
    candidate = os.environ["S64C_CANDIDATE_SHA"]
    if len(candidate) != 40 or any(c not in "0123456789abcdef" for c in candidate):
        raise RuntimeError("exact full lowercase candidate SHA required")
    if git("rev-parse", "HEAD") != candidate or git("diff", "--name-only", "HEAD"):
        raise RuntimeError("candidate mismatch or tracked source drift")
    # The copy is frozen approval provenance, not a new normative L1 revision.
    if not L1_COPY.is_file():
        raise RuntimeError("missing locked L1 provenance copy")
    root.mkdir(parents=True, exist_ok=False)
    (root / "inputs").mkdir()
    source = manifest()
    ctx = {"candidate": candidate, "execution": git("rev-parse", "HEAD"),
           "tree": git("rev-parse", "HEAD^{tree}"), "run": os.environ["S64C_RUN_KEY"],
           "started": now(), "manifest": source}
    dump(root / "inputs/context.json", ctx)
    create(root / "inputs/input-manifest.sha256",
           "".join(value + "  " + path + "\n" for path, value in source.items()))
    create(root / "inputs/run-context.txt",
           "\n".join(k + "=" + str(ctx[k]) for k in ("candidate", "execution", "tree", "run", "started")) +
           "\nK1x/probe provenance: exact original source is retained below.\n")
    files = [
        Path("tools/contracts/c02_measurement_cases.json"),
        Path("tools/contracts/c02_measurement_cases.beta_final.json"), L1_COPY,
        Path("app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt"),
        Path("app/src/test/java/com/jay/fxi/data/remote/S6KrxK1xFollowupHostContractTest.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/S64cAssembly.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/S64cRigHooks.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/S64cW09.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/S64cW09Faults.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/S64cW09Long.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/W09Evidence.kt"),
        Path("app/src/test/java/com/jay/fxi/budget/NginxLimitModel.kt"),
        Path("tools/contracts/c02_w09_evidence.py"),
        Path("app/src/test/resources/krx/s64c/contract_rows.s1048.r1.json"),
    ]
    for path in files:
        target = root / "inputs/source" / path
        target.parent.mkdir(parents=True, exist_ok=True)
        with path.open("rb") as reader, target.open("xb") as writer:
            shutil.copyfileobj(reader, writer)
    # Both sides have independent preflight records even after the other side fails.
    for side in TASKS:
        (root / side).mkdir()
        dump(root / side / "preflight.json", {"ready": True, "paths_absent": [str(p) for p in outputs(side)]})


def measure(root, side):
    target = root / side
    task, _, cap = TASKS[side]
    status = {"task": task, "start": now(), "rc": None, "timeout": False,
              "cancelled": False, "not_run": None, "cap_seconds": cap,
              "candidate": os.environ["S64C_CANDIDATE_SHA"]}
    try:
        if not integrity(root):
            status["not_run"] = "candidate_or_source_mismatch"
            return 1
        for path in outputs(side):
            absent(path)
        # Gradle invocations are sequential. Test caching is disabled in both argv and task.
        argv = ["./gradlew", "--no-daemon", "--no-build-cache", "--max-workers=2",
                "--console=plain", ":app:" + task]
        status["argv"] = argv
        create(target / "run-context.txt", (root / "inputs/run-context.txt").read_text())
        begun = time.monotonic()
        with (target / "gradle.log").open("xb") as log:
            # File redirection cannot lose Gradle's rc as a shell tee pipeline could.
            process = subprocess.Popen(argv, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
            def cancel(signum, _frame):
                status["cancelled"] = True
            previous = {sig: signal.signal(sig, cancel) for sig in (signal.SIGTERM, signal.SIGINT)}
            try:
                deadline = begun + cap - 15
                while process.poll() is None and time.monotonic() < deadline and not status["cancelled"]:
                    time.sleep(0.1)
                if process.poll() is None:
                    status["timeout"] = not status["cancelled"]
                    os.killpg(process.pid, signal.SIGTERM)
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        os.killpg(process.pid, signal.SIGKILL)
                        process.wait(timeout=5)
                status["rc"] = process.returncode
            finally:
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait(timeout=5)
                for sig, handler in previous.items():
                    signal.signal(sig, handler)
        status["elapsed_seconds"] = time.monotonic() - begun
        status["integrity_after"] = integrity(root)
        if status["timeout"] or status["cancelled"] or not status["integrity_after"]:
            return 1
        return status["rc"] if status["rc"] >= 0 else 128 - status["rc"]
    except Exception as error:
        status["not_run"] = status["not_run"] or type(error).__name__ + ": " + str(error)
        return 1
    finally:
        status["end"] = now()
        try:
            after = manifest()
            create(target / "source-manifest.after.sha256",
                   "".join(value + "  " + path + "\n" for path, value in after.items()))
        except Exception as error:
            status["source_manifest_error"] = str(error)
        dump(target / "measure.json", status)


def validator(root, side, table):
    target = root / side
    _, cases, _ = TASKS[side]
    measure_status = json.loads((target / "measure.json").read_text()) if (target / "measure.json").is_file() else None
    ctx = context(root)
    if not measure_status or measure_status["not_run"]:
        result = {"rc": None, "not_run": "no_current_measurement", "at": now()}
        create(target / ("table.md" if table else "verify.txt"), "NOT_RUN: no current measurement\n")
        dump(target / ("table.json" if table else "verify.json"), result)
        return 1
    name = "c02_measurement_table.py" if table else "verify_cutover_acceptance.py"
    argv = ["python3", "tools/contracts/" + name, "tools/contracts/" + cases, str(outputs(side)[0])]
    if table:
        argv += ["--sha", ctx["execution"], "--run", ctx["run"] + "-" + side,
                 "--status", os.environ["S64C_MEASURE_OUTCOME"]]
    path = target / ("table.md" if table else "verify.txt")
    with path.open("xb") as handle:
        result = subprocess.run(argv, stdout=handle, stderr=subprocess.STDOUT, check=False)
    dump(target / ("table.json" if table else "verify.json"), {"argv": argv, "rc": result.returncode, "at": now()})
    return result.returncode


def collect(root, side):
    target = root / side
    records = {}
    measure_status = json.loads((target / "measure.json").read_text()) if (target / "measure.json").is_file() else {}
    errors = []
    # Never collect pre-existing XML after path_exists/not_run.
    if not measure_status or measure_status.get("not_run"):
        records["not_run"] = measure_status.get("not_run", "measurement_step_not_started")
    else:
        for kind, source in zip(("xml", "html", "binary"), outputs(side)):
            try:
                absent(target / kind)
                if not source.is_dir() or source.is_symlink():
                    raise RuntimeError("absent_output: " + str(source))
                for item in source.rglob("*"):
                    if item.is_symlink():
                        raise RuntimeError("symlink_output: " + str(item))
                shutil.copytree(source, target / kind)
                original = {str(p.relative_to(source)): digest(p) for p in source.rglob("*") if p.is_file()}
                copied = {str(p.relative_to(target / kind)): digest(p) for p in (target / kind).rglob("*") if p.is_file()}
                if original != copied:
                    raise RuntimeError("collection_byte_mismatch")
                records[kind] = original
            except Exception as error:
                errors.append(str(error))
    result = {"measurement": measure_status,
              "outcome": os.environ.get("S64C_MEASURE_OUTCOME"),
              "conclusion": os.environ.get("S64C_MEASURE_CONCLUSION"),
              "integrity_after": integrity(root), "collection": records, "errors": errors, "ended": now()}
    for stage in ("verify", "table"):
        path = target / (stage + ".json")
        result[stage] = json.loads(path.read_text()) if path.is_file() else {"not_run": "stage_not_started"}
    dump(target / "status.json", result)
    values = {str(p.relative_to(target)): digest(p) for p in sorted(target.rglob("*")) if p.is_file()}
    create(target / "collection-manifest.sha256", "".join(v + "  " + k + "\n" for k, v in values.items()))
    # Collect success means copies exist, never that tests/verifiers passed.
    return 1 if errors or records.get("not_run") or not result["integrity_after"] else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "measure", "verify", "table", "collect"))
    parser.add_argument("side", nargs="?", choices=tuple(TASKS))
    args = parser.parse_args()
    root = root_path()
    if args.action == "prepare":
        prepare(root)
        return 0
    if not args.side:
        parser.error("side required")
    if args.action == "measure":
        return measure(root, args.side)
    if args.action in ("verify", "table"):
        return validator(root, args.side, args.action == "table")
    return collect(root, args.side)


if __name__ == "__main__":
    sys.exit(main())
