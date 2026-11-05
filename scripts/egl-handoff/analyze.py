from pathlib import Path
import json,re,statistics,sys
root=Path(sys.argv[1]); runs=[]
for path in sorted(root.glob('*/handoff.txt')):
 frames=[]
 for line in path.read_text().splitlines():
  if not line.startswith('frame='): continue
  fields=dict(re.findall(r'(\w+)=([^ ]+)',line))
  frames.append(fields)
 analysis=path.parent/'run-01/analysis.json'
 if not analysis.exists(): raise RuntimeError(f'No decoded analysis: {analysis}')
 if not frames: raise RuntimeError(f'No frame submission records: {path}')
 decoded=json.loads(analysis.read_text())
 times=[int(f['ns']) for f in frames]
 def timing(key):
  values=sorted(int(f[key]) for f in frames if key in f)
  return dict(median_ns=statistics.median(values),max_ns=max(values),p95_ns=values[int((len(values)-1)*.95)]) if values else None
 record=dict(run=path.parent.name,encoded_passed=decoded['passed'],decoded_frames=len(decoded['frames']),handoff_frames=len(frames),
  pts_increasing=all(a<b for a,b in zip(times,times[1:])),
  first_pts_delta_ns=times[0]-decoded['frames'][0]['pts_us']*1000 if frames else None,
  subsequent_pts_within_6us=len(times)==len(decoded['frames']) and all(abs(t-f['pts_us']*1000)<=6000 for t,f in list(zip(times,decoded['frames']))[1:]),
  ownership_match=all(f['draw']==f['target'] for f in frames),
  threads=sorted(set(f['tid'] for f in frames)),contexts=sorted(set(f['ctx'] for f in frames)),
  all_calls_true=all(f.get('present')=='true' and f.get('swap')=='true' for f in frames),
  frame_count_matches=len(frames)==len(decoded['frames']),
  pbo_gl_errors=[int(f['pboError']) for f in frames if f.get('pboError','0')!='0'],
  capture_skipped=sum(f.get('captureSkipped')=='true' for f in frames),
  diagnostic=timing('diagnosticNs'),swap=timing('swapNs'),
  failed_frames=[f for f in decoded['frames'] if f['errors']])
 runs.append(record)
(root/'handoff-analysis.json').write_text(json.dumps(runs,indent=2))
for r in runs: print(json.dumps({k:v for k,v in r.items() if k!='failed_frames'}))
