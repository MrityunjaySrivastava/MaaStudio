import cv2,json,re,sys
from pathlib import Path
root=Path(sys.argv[1]);results=[]
def color(rgb):
 r,g,b=rgb
 if r>180 and g<80 and b<80:return 'red'
 if b>180 and g<80 and r<80:return 'blue'
 if r>180 and g>180 and b<80:return 'yellow'
 if min(rgb)>200:return 'white'
 if max(rgb)-min(rgb)<12:return 'neutral'
 return 'other'
for record in sorted(root.glob('*/handoff.txt')):
 lines=record.read_text().splitlines()
 captured={re.search(r' ns=(\d+)',line)[1]:line for line in lines if line.startswith('sample ')}
 rows=[captured.get(re.search(r' ns=(\d+)',line)[1],line) for line in lines if line.startswith('frame=')]
 cap=cv2.VideoCapture(str(record.parent/'run-01/export.mp4'));cap.set(cv2.CAP_PROP_ORIENTATION_AUTO,1);frames=[]
 for line in rows:
  ok,image=cap.read()
  if not ok:break
  samples=re.findall(r' p([.\d]+),([.\d]+)=(\d+),(\d+),(\d+),(\d+),',line)
  if not samples:continue
  height,width=image.shape[:2];diffs=[]
  for x,y,r,g,b,a in samples:
   # 1920x1080 encoder raster + MP4 rotation 90; GL has a bottom origin.
   px=min(width-1,int(float(y)*width));py=min(height-1,int(float(x)*height))
   decoded=image[py,px][::-1].tolist();rendered=list(map(int,[r,g,b]))
   delta=max(abs(c-d) for c,d in zip(rendered,decoded))
   mismatch=color(rendered)!=color(decoded) or (color(rendered)=='neutral' and abs(sum(rendered)-sum(decoded))/3>15)
   diffs.append(dict(raw_gl=[float(x),float(y)],rendered=rendered,decoded=decoded,delta=delta,alpha=int(a),mismatch=mismatch))
  pts=int(re.search(r' ns=(\d+)',line)[1])
  frames.append(dict(pts_ns=pts,max_delta=max(p['delta'] for p in diffs),mismatches=[p for p in diffs if p['mismatch']]))
 cap.release()
 result=dict(run=record.parent.name,frames=len(frames),submission_records=len(rows),capture_complete=bool(rows) and len(frames)==len(rows),mismatched_frames=[f for f in frames if f['mismatches']])
 results.append(result)
(root/'pixel-comparison.json').write_text(json.dumps(results,indent=2))
for r in results:print(r['run'],r['frames'],'capture complete',r['capture_complete'],'mismatched frames',len(r['mismatched_frames']))
