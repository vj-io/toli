#!/usr/bin/env python3
"""Reads the job logs that run.sh saved and prints one table. The rules are in README.md."""
import json, pathlib, statistics, sys

TUNING = {"split-01", "gst-04", "todo-06", "kharcha-11"}


def passed(proof):
    return bool(proof["results"]) and all(r["pass"] for r in proof["results"]) and not proof.get("consoleErrors")


def read(path):
    log = [json.loads(line) for line in path.read_text().splitlines() if line.startswith("{")]
    events = [(e["at"], e["event"]["t"], e["event"]) for e in log]
    of = lambda kind: [e for _, k, e in events if k == kind]
    checks, built, proofs = of("checks"), of("built"), [e["proof"] for e in of("proved")]
    row = {"id": path.stem, "valid": bool(checks and built), "entries": len(log)}
    if not row["valid"]:
        return row
    first = next((p for p in proofs if p["version"] == built[0]["version"]), None)
    done = events[-1][1] == "done"
    if done:  # Done without a full pass would be a bug in Toli, so it stops the report.
        assert any(p["version"] == events[-1][2]["version"] and passed(p) for p in proofs), f"{path.stem}: Done without proof"
    return row | {
        "checks": len(checks[-1]["checks"]), "first": bool(first and passed(first)), "failed": sum(not r["pass"] for r in first["results"]) if first else None,
        "rounds": len(of("race")), "done": done, "seconds": round((events[-1][0] - events[0][0]) / 1000),
        "model_s": round(sum(e["ms"] for k in ("checks", "planned", "built") for e in of(k)) / 1000), "why": next((e["why"] for e in of("stopped")), "the test run ended before the job did"),
    }


if __name__ == "__main__":  # bench/score2.py reuses read()
    rows = [read(p) for p in sorted(pathlib.Path(sys.argv[1]).glob("*.jsonl"))]
    print("| Task | Checks | First version | Rounds of fixes | Result | Seconds | of them model |\n|---|---|---|---|---|---|---|")
    for r in rows:
        name = r["id"] + (" (tuning)" if r["id"] in TUNING else "")
        if not r["valid"]:
            print(f"| {name} | not counted, {r['entries']} log entries |")
            continue
        first = "passed" if r["first"] else "repaired before its test" if r["failed"] is None else f"{r['failed']} of {r['checks']} failed" if r["failed"] else "page error"
        print(f"| {name} | {r['checks']} | {first} | {r['rounds']} | {'Done' if r['done'] else 'Stopped: ' + r['why']} | {r['seconds']} | {r['model_s']} |")
    scored = [r for r in rows if r["valid"] and r["id"] not in TUNING]
    if scored:
        n = len(scored)
        print(f"\nScored tasks: {n} of 16. Not counted: {sum(not r['valid'] for r in rows)}.")
        print(f"First try {sum(r['first'] for r in scored)}/{n}, finished {sum(r['done'] for r in scored)}/{n}, "
              f"caught {sum(r['done'] and not r['first'] for r in scored)}, stopped {sum(not r['done'] for r in scored)}. "
              f"Median time {statistics.median(r['seconds'] for r in scored):.0f} s.")
