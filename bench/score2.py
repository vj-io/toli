#!/usr/bin/env python3
"""score2.py <folder>: one phone against a crew (run2.sh). One row per job, then one row per request and arm.

A folder with no run2.sh jobs (no "ARM" line in any .txt) is scored as run.sh results instead, with report.py's numbers.
Seconds run from the first to the last entry of the job's log and count only for jobs that ended Done (time to proved).
"""
import json, pathlib, re, statistics, sys

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from report import TUNING, read  # noqa: E402

LOCAL = "on this phone"  # how a built or checks event names a model that ran on the phone itself


def entries(path):
    return [json.loads(l) for l in path.read_text().splitlines() if l.startswith("{")] if path.exists() else []


def job(txt):
    t = txt.read_text(errors="replace")
    head = re.search(r"^ARM (\S+) task (\S+) tag (\S+)", t, re.M)
    if not head:
        return None
    r = {"arm": head[1], "task": head[2], "tag": head[3], "why_not": []}
    for k in ("before", "after"):
        m = re.search(rf"^{k} op (\S+) (\S+) ss (\S+) (\S+)", t, re.M)
        r[k] = {"op": (m[1], m[2]), "ss": (m[3], m[4])} if m else None
    log = entries(txt.with_suffix(".jsonl"))
    if not log:
        r.update(valid=False, done=False, seconds=None, rounds=0, independent=False, models="-", prover="-", end="no job log")
        r["why_not"].append("no job log")
        return r
    row = read(txt.with_suffix(".jsonl"))
    es = [e["event"] for e in log]
    of = lambda kind: [e for e in es if e["t"] == kind]
    checks, built, proofs = of("checks"), of("built"), [e["proof"] for e in of("proved")]
    nodes = {e["node"] for e in log} | {p["by"] for p in proofs}
    cm, bm = (checks[-1].get("model", "") if checks else ""), (built[0].get("model", "") if built else "")
    r.update(valid=row["valid"], done=row.get("done", False), rounds=row.get("rounds", 0), first=row.get("first"),
             seconds=row.get("seconds") if row.get("done") else None, end="Done" if row.get("done") else "Stopped: " + row.get("why", "not valid"),
             independent=bool(checks and built and checks[-1]["by"] != built[0]["by"] and cm != bm),
             models=f"checks {cm or '-'}, app {bm or '-'}", prover=", ".join(sorted({p["device"] for p in proofs})) or "-",
             end_heat=(proofs[-1]["metrics"].get("batteryTempC"), proofs[-1]["metrics"].get("thermalStatus")) if proofs else None)
    if not row["valid"]:
        r["why_not"].append(f"not counted ({row['entries']} log entries; README rule 3)")
    # Arm identity: the arm that ran is the arm that was asked for. It checks the set-up (phones, the model each phone loaded, who wrote
    # the app), not outcomes: in B the Galaxy may fail to write the checks in time and leave them to the Lead; that is a result.
    host, _, join = t.partition("=== join (Galaxy)")
    loaded = lambda part: (re.findall(r"ToliTest\(\s*\d+\): arm \S+ model (\S+)", part) or ["none"])[0]  # "null" = a cloud model
    r["loaded"] = (loaded(host), loaded(join) if join else "-")
    a, two, e2b = r["arm"], len(nodes) >= 2, "gemma-4-E2B"
    cloud_app = bool(bm) and LOCAL not in bm
    want = {"A": (not two, r["loaded"] == ("null", "-"), cloud_app), "B": (two, r["loaded"] == ("null", e2b), cloud_app),
            "C": (two, r["loaded"] == ("null", "null"), cloud_app), "D": (not two, r["loaded"] == (e2b, "-"), LOCAL in bm),
            "E": (two, r["loaded"] == (e2b, e2b), LOCAL in bm)}.get(a)
    if want is None:
        r["why_not"].append(f"unknown arm {a}")
    else:
        if not want[0]:
            r["why_not"].append(f"{len(nodes)} phone(s) in the log")
        if not want[1]:
            r["why_not"].append(f"models loaded (OnePlus, Galaxy) {r['loaded']}")
        if not want[2]:
            r["why_not"].append(f"app written by {bm or 'nobody'}")
    return r


def rise(r, phone):
    try:
        b, a = r["before"][phone], r["after"][phone]
        return (int(a[0]) - int(b[0])) / 10, b[1], a[1]
    except (TypeError, ValueError):
        return None


def span(xs):
    return f"{statistics.median(xs):.0f} s ({min(xs)} to {max(xs)})" if xs else "-"


def crew(folder, rows):
    print("| Job | Arm | Request | End | Seconds to proved | Rounds of fixes | Checks by another model | Models | Proved on | Last proof: battery C, thermal | OnePlus battery rise, thermal before/after | Galaxy battery rise, thermal before/after | Arm identity |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for r in rows:
        heat = []
        for ph in ("op", "ss"):
            x = rise(r, ph)
            heat.append(f"{x[0]:+.1f} C, {x[1]}/{x[2]}" if x else "-")
        print(f"| {r['tag']} | {r['arm']} | {r['task']} | {r['end']} | {r['seconds'] if r['seconds'] is not None else '-'} | {r['rounds']} | "
              f"{'yes' if r['independent'] else 'no'} | {r['models']} | {r['prover']} | {'%s, %s' % r['end_heat'] if r.get('end_heat') else '-'} | {heat[0]} | {heat[1]} | {'ok' if not r['why_not'] else 'NOT COUNTED: ' + '; '.join(r['why_not'])} |")
    ok = [r for r in rows if not r["why_not"]]
    cells = {}
    for r in ok:
        cells.setdefault((r["task"], r["arm"]), []).append(r)
    print("\n| Request | Arm | n | Done | Seconds to proved, median (range) | Rounds of fixes per job | Checks by another model | OnePlus battery rise per job |")
    print("|---|---|---|---|---|---|---|---|")
    for (task, arm), rs in sorted(cells.items()):
        secs = [r["seconds"] for r in rs if r["seconds"] is not None]
        rises = [rise(r, "op") for r in rs]
        print(f"| {task} | {arm} | {len(rs)} | {sum(r['done'] for r in rs)}/{len(rs)} | {span(secs)} | {', '.join(str(r['rounds']) for r in rs)} | "
              f"{sum(r['independent'] for r in rs)} of {len(rs)} | {', '.join(f'{x[0]:+.1f} C' if x else '-' for x in rises)} |")
    print(f"\nCounted jobs: {len(ok)} of {len(rows)}.")
    # "Faster" only with at least two counted jobs in each cell, every one Done, and ranges that do not overlap: one run each shows nothing.
    for task in sorted({t for t, _ in cells}):
        for one, two in (("A", "B"), ("A", "C"), ("D", "E")):
            x, y = cells.get((task, one), []), cells.get((task, two), [])
            if not x or not y:
                continue
            sx, sy = [r["seconds"] for r in x], [r["seconds"] for r in y]
            if len(sx) < 2 or len(sy) < 2:
                print(f"{task} {one} vs {two}: not compared, fewer than 2 runs in a cell ({span([v for v in sx if v is not None])} against {span([v for v in sy if v is not None])})")
            elif None in sx or None in sy:
                print(f"{task} {one} vs {two}: not compared, a job did not end Done")
            elif max(sx) < min(sy):
                print(f"{task} {one} vs {two}: no overlap, {one} faster ({span(sx)} against {span(sy)})")
            elif max(sy) < min(sx):
                print(f"{task} {one} vs {two}: no overlap, {two} faster ({span(sy)} against {span(sx)})")
            else:
                print(f"{task} {one} vs {two}: ranges overlap ({span(sx)} against {span(sy)}), no faster claim")


def single(folder):
    rows = [read(p) for p in sorted(folder.glob("*.jsonl"))]
    scored = [r for r in rows if r["valid"] and r["id"] not in TUNING]
    n = len(scored)
    print(f"No run2.sh jobs here; scored as run.sh results. Scored tasks: {n}. Not counted: {sum(not r['valid'] for r in rows)}.")
    if n:
        print(f"Finished {sum(r['done'] for r in scored)}/{n}, first try {sum(r['first'] for r in scored)}/{n}. "
              f"Median time {statistics.median(r['seconds'] for r in scored):.0f} s.")


if __name__ == "__main__":
    folder = pathlib.Path(sys.argv[1])
    rows = [r for r in (job(p) for p in sorted(folder.glob("*.txt"))) if r]
    crew(folder, rows) if rows else single(folder)
