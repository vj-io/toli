"""score.py <jobs dir> | --check <job .txt>: rows per job, arm-identity checks, per-pair table and the pre-registered rule."""
import json, os, re, sys, glob

def job(txt):
    t = open(txt, errors='replace').read()
    r = {'file': os.path.basename(txt)[:-4], 'why_excluded': []}
    head = re.search(r'^ARM (\S+) task (\S+) model (\S+) gpu (\S+) gpuSpec (\S+) tag (\S+)', t, re.M)
    if not head: return None  # still cooling, or stopped before the job
    r['arm'], r['task'], r['tag'] = head[1], head[2], head[6]
    w = re.search(r'^WAIT start (\S+ \S+).*\n(?:.*\n)*?WAIT end (\S+ \S+) cooling cap: (\w+)', t, re.M)
    r['wait'] = (w[1][11:16], w[2][11:16], w[3]) if w else ('?', '?', '?')
    heat = re.findall(r'^(before|after) battery (\d+) thermal (\S*) (\S+ \S+)', t, re.M)
    r['heat'] = {k: (int(b) / 10, th, at) for k, b, th, at in heat}  # at: full date and time, so order survives midnight
    sb = re.search(r'^speed files before: (.*)$', t, re.M); sa = re.search(r'^speed files after: (.*)$', t, re.M)
    st = re.search(r'^speedtest process after: \[(.*)\]', t, re.M)
    armline = re.search(r'ToliTest\(\s*\d+\): arm (\S+) model (\S+) forceGpu (\S+) gpuSpec (\S+)', t)
    end = re.search(r'model at the end: LocalStats\(([^)]*)\)', t)
    r['backend'] = re.search(r'backend=(\w+)', end[1])[1] if end else None
    r['tps'] = re.search(r'decodeTps=([\d.]+|null)', end[1])[1] if end else None
    r['peak'] = re.search(r'peakMemMb=(\d+|null)', end[1])[1] if end else None
    r['crashed'] = 'Process crashed' in t
    want_gpu = r['arm'] == 'gpu-off'
    if not armline: r['why_excluded'].append('no arm line (test did not start)')
    else:
        if armline[3] != str(want_gpu).lower(): r['why_excluded'].append(f'forceGpu {armline[3]}')
        if armline[4] != 'false': r['why_excluded'].append(f'gpuSpec {armline[4]}')
    if r['backend'] and r['backend'] != ('gpu' if want_gpu else 'cpu'): r['why_excluded'].append(f"backend at the end {r['backend']}")
    if not st or st[1].strip(): r['why_excluded'].append(f"speedtest process after the job [{st[1] if st else '?'}]")
    if not sb or not sa or sb[1] != sa[1]: r['why_excluded'].append('speed files changed during the job')
    js = txt[:-4] + '.jsonl'
    if not os.path.exists(js) or os.path.getsize(js) == 0:
        if not r['crashed']: r['why_excluded'].append('no job log (no job started)')
        r.update(end_state='crashed' if r['crashed'] else 'no job', model_error=r['crashed'], versions=[], checks=0, secs=None, built=0, checks_hash='-', version_ids=[])
        return r
    ev = [json.loads(l) for l in open(js)]; es = [e['event'] for e in ev]
    checks = [e for e in es if e['t'] == 'checks']; r['checks'] = len(checks[-1]['checks']) if checks else 0
    built = [e for e in es if e['t'] == 'built']; r['built'] = len(built)
    if any('gemma-4-E2B on this phone' not in (e.get('model') or '') for e in built): r['why_excluded'].append('a version not written by gemma-4-E2B on this phone')
    r['versions'] = [f"{sum(x['pass'] for x in e['proof']['results'])}/{len(e['proof']['results'])}" for e in es if e['t'] == 'proved']
    import hashlib; r['checks_hash'] = hashlib.sha256(json.dumps(checks[-1]['checks'] if checks else None, sort_keys=True).encode()).hexdigest()[:8]
    r['version_ids'] = [e['version'][:8] for e in built]
    done = [e for e in es if e['t'] == 'done']; stopped = [e for e in es if e['t'] == 'stopped']
    r['end_state'] = 'done' if done else (f"stopped: {stopped[-1].get('why', '')}" if stopped else ('crashed' if r['crashed'] else 'cut off at 15 min'))
    r['model_error'] = r['crashed'] or bool(stopped and stopped[-1].get('why', '').startswith('The model'))
    r['secs'] = round((ev[-1]['at'] - ev[0]['at']) / 1000)
    return r

if sys.argv[1] == '--check':
    r = job(sys.argv[2]); print('excluded: no ARM line' if r is None else 'ok' if not r['why_excluded'] else 'excluded: ' + '; '.join(r['why_excluded'])); sys.exit()

rows = [r for r in (job(f) for f in sorted(glob.glob(os.path.join(sys.argv[1], '*.txt')))) if r]
print('| Job | Arm | Task | Cooling wait (start-end, cap) | End | Checks passed per proved version | Built (version ids) | Checks id | Seconds | Backend, write tok/s, peak MB at the end | Battery, thermal before / after | Arm identity |')
print('|---|---|---|---|---|---|---|---|---|---|---|---|')
for r in rows:
    b, a = r['heat'].get('before', ('?', '?', '')), r['heat'].get('after', ('?', '?', ''))
    tps = f"{float(r['tps']):.1f}" if r['tps'] not in (None, 'null') else '-'
    end = f"{r['backend']}, {tps}, {r['peak']}" if r['backend'] else 'not logged'
    print(f"| {r['file']} | {r['arm']} | {r['task']} | {r['wait'][0]}-{r['wait'][1]}, {r['wait'][2]} | {r['end_state']} | {', '.join(r['versions']) or '-'} (of {r['checks']} written) | {r['built']} ({' '.join(r['version_ids'])}) | {r['checks_hash']} | {r['secs']} | {end} | {b[0]} C, {b[1]} / {a[0]} C, {a[1]} | {'ok' if not r['why_excluded'] else 'EXCLUDED: ' + '; '.join(r['why_excluded'])} |")
pairs = {}
for r in rows:
    k = re.match(r'(pair\d)', r['tag'])[1]; pairs.setdefault(k, {})[r['arm']] = r  # a re-run (tag ...-rerun) replaces the first try
print(); print('| Pair | Task | Order | cpu-on | gpu-off | Pair evaluated |'); print('|---|---|---|---|---|---|')
ev = []; 
for k in sorted(pairs):
    p = pairs[k]
    if set(p) != {'cpu-on', 'gpu-off'}: print(f'| {k} | | | | | no: missing arm |'); continue
    order = 'cpu-on first' if p['cpu-on']['heat'].get('before', (0, 0, ''))[2] < p['gpu-off']['heat'].get('before', (0, 0, ''))[2] else 'gpu-off first'
    ok = not p['cpu-on']['why_excluded'] and not p['gpu-off']['why_excluded']
    print(f"| {k} | {p['cpu-on']['task']} | {order} | {p['cpu-on']['end_state']} | {p['gpu-off']['end_state']} | {'yes' if ok else 'no'} |")
    if ok: ev.append(p)
done_c = sum(p['cpu-on']['end_state'] == 'done' for p in ev); done_g = sum(p['gpu-off']['end_state'] == 'done' for p in ev)
merr = [p['gpu-off']['file'] for p in ev if p['gpu-off']['model_error']]
print(); print(f'Evaluated pairs: {len(ev)} of {len(pairs)}. Done: cpu-on in {done_c}, gpu-off in {done_g}. gpu-off model errors: {merr or "none"}.')
if len(ev) < 3: print('Verdict: none (fewer than 3 evaluated pairs).')
elif done_g >= done_c and not merr: print('Verdict under the rule: keep the GPU for jobs.')
else: print('Verdict under the rule: recommend jobs on the CPU (the self-test verdict then governs only reading).')
