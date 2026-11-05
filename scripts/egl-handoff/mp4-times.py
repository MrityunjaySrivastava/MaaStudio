import struct,json,sys
from pathlib import Path
data=Path(sys.argv[1]).read_bytes()
def boxes(start,end):
 while start+8<=end:
  n,kind=struct.unpack_from('>I4s',data,start);head=8
  if n==1: n=struct.unpack_from('>Q',data,start+8)[0];head=16
  if n==0:n=end-start
  if n<head or start+n>end:raise ValueError('Invalid atom')
  yield kind,start+head,start+n
  start+=n
def find(parent,kind):return next((b for b in boxes(*parent) if b[0]==kind),None)
def child(b,kind):return find((b[1],b[2]),kind)
moov=find((0,len(data)),b'moov')
for trak in [b for b in boxes(moov[1],moov[2]) if b[0]==b'trak']:
 mdia=child(trak,b'mdia');handler=child(mdia,b'hdlr')
 if data[handler[1]+8:handler[1]+12]!=b'vide':continue
 mdhd=child(mdia,b'mdhd');p=mdhd[1];scale=struct.unpack_from('>I',data,p+(20 if data[p] else 12))[0]
 stbl=child(child(mdia,b'minf'),b'stbl');stts=child(stbl,b'stts');p=stts[1]
 n=struct.unpack_from('>I',data,p+4)[0];dts=[];current=0
 for i in range(n):
  count,delta=struct.unpack_from('>II',data,p+8+i*8)
  for _ in range(count):dts.append(current);current+=delta
 ctts=child(stbl,b'ctts');offsets=[]
 if ctts:
  p=ctts[1];n=struct.unpack_from('>I',data,p+4)[0]
  for i in range(n):
   count,offset=struct.unpack_from('>I'+('i' if data[p] else 'I'),data,p+8+i*8);offsets.extend([offset]*count)
 else:offsets=[0]*len(dts)
 edts=child(trak,b'edts');elst=child(edts,b'elst') if edts else None
 print(json.dumps(dict(timescale=scale,pts_us=[round((d+o)*1000000/scale) for d,o in zip(dts,offsets)],edit_list_hex=data[elst[1]:elst[2]].hex() if elst else None),indent=2))
