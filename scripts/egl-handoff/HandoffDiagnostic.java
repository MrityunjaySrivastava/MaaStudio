package com.maastudio.app;
import android.opengl.*;
import android.os.Process;
import java.io.*;
import java.nio.*;
/** TEMPORARY diagnostic: no production behavior correction. */
public final class HandoffDiagnostic {
 private static final File dir=new File("/data/user/"+(Process.myUid()/100000)+"/com.maastudio.app/cache");
 private static final boolean read=new File(dir,"qa-handoff-read.flag").exists();
 private static final boolean finish=new File(dir,"qa-handoff-finish.flag").exists();
 private static final boolean flush=new File(dir,"qa-handoff-flush.flag").exists();
 private static final boolean pbo=new File(dir,"qa-handoff-pbo.flag").exists();
 private static final boolean delay=new File(dir,"qa-handoff-delay.flag").exists();
 private static final int[] buffers=new int[3];
 private static final long[] fences=new long[3],bufferPts=new long[3];
 private static final float[] points={.13f,.5f,.58f,.87f};
 private static boolean initialized;
 private static final StringBuilder records=new StringBuilder();
 private static final ByteBuffer pixel=ByteBuffer.allocateDirect(4);
 private static long pts;
 private static int frames;
 public static boolean eglPresentationTimeANDROID(EGLDisplay display,EGLSurface surface,long ns) {
  long start=System.nanoTime();
  if(pbo) collect();
  pts=ns;
  int[] size=new int[2];
  EGL14.eglQuerySurface(display,surface,EGL14.EGL_WIDTH,size,0);
  EGL14.eglQuerySurface(display,surface,EGL14.EGL_HEIGHT,size,1);
  records.append("frame=").append(frames++).append(" ns=").append(ns)
   .append(" tid=").append(Thread.currentThread().getId())
   .append(" ctx=").append(EGL14.eglGetCurrentContext().getNativeHandle())
   .append(" draw=").append(EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW).getNativeHandle())
   .append(" target=").append(surface.getNativeHandle()).append(" size=").append(size[0]).append('x').append(size[1])
   .append(" read=").append(read).append(" finish=").append(finish).append(" flush=").append(flush).append(" pbo=").append(pbo).append(" delay=").append(delay);
  if(delay) android.os.SystemClock.sleep(5);
  if(finish) GLES20.glFinish();
  if(flush) GLES20.glFlush();
  if(pbo) {capture(size,ns);records.append(" pboError=").append(GLES20.glGetError());}
  if(frames==1) records.append(" glVersion=").append(GLES20.glGetString(GLES20.GL_VERSION).replace(' ','_'));
  if(read) {
   // Surface is landscape with a portrait rotation: sample a grid in raw raster space.
   for(float y:new float[]{.13f,.5f,.58f,.87f}) for(float x:new float[]{.13f,.5f,.58f,.87f}) {
    pixel.clear(); GLES20.glReadPixels((int)(size[0]*x),(int)(size[1]*y),1,1,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixel);
    records.append(" p").append(x).append(',').append(y).append('=');
    for(int i=0;i<4;i++) records.append(pixel.get(i)&255).append(',');
   }
  }
  boolean ok=EGLExt.eglPresentationTimeANDROID(display,surface,ns);
  records.append(" present=").append(ok).append(" diagnosticNs=").append(System.nanoTime()-start);
  return ok;
 }
 public static boolean eglSwapBuffers(EGLDisplay display,EGLSurface surface) {
  long start=System.nanoTime(); boolean ok=EGL14.eglSwapBuffers(display,surface);
  records.append(" swap=").append(ok).append(" swapNs=").append(System.nanoTime()-start).append('\n');
  return ok;
 }
 public static void flush() {
  if(pbo) collect();
  try(FileWriter out=new FileWriter(new File(dir,"qa-handoff.txt"),true)) {out.write(records.toString()); records.setLength(0);}
  catch(IOException e) {throw new RuntimeException(e);}
 }
 private static void capture(int[] size,long ns) {
  int[] previous=new int[1];GLES20.glGetIntegerv(GLES30.GL_PIXEL_PACK_BUFFER_BINDING,previous,0);
  if(!initialized) {GLES30.glGenBuffers(3,buffers,0);initialized=true;}
  int slot=-1;for(int i=0;i<3;i++)if(fences[i]==0){slot=i;break;}
  if(slot<0){records.append(" captureSkipped=true");return;}
  GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER,buffers[slot]);
  GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER,64,null,GLES30.GL_STREAM_READ);
  int offset=0;
  for(float y:points)for(float x:points){
   GLES30.glReadPixels((int)(size[0]*x),(int)(size[1]*y),1,1,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,offset);offset+=4;
  }
  fences[slot]=GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE,0);bufferPts[slot]=ns;
  GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER,previous[0]);
 }
 private static void collect() {
  if(!initialized)return;
  int[] previous=new int[1];GLES20.glGetIntegerv(GLES30.GL_PIXEL_PACK_BUFFER_BINDING,previous,0);
  for(int slot=0;slot<3;slot++) {
   if(fences[slot]==0)continue;
   int status=GLES30.glClientWaitSync(fences[slot],0,0);
   if(status!=GLES30.GL_ALREADY_SIGNALED && status!=GLES30.GL_CONDITION_SATISFIED)continue;
   long start=System.nanoTime();GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER,buffers[slot]);
   ByteBuffer mapped=(ByteBuffer)GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER,0,64,GLES30.GL_MAP_READ_BIT);
   records.append("sample ns=").append(bufferPts[slot]);
   if(mapped!=null) {
    int offset=0;
    for(float y:points)for(float x:points) {
     records.append(" p").append(x).append(',').append(y).append('=');
     for(int c=0;c<4;c++)records.append(mapped.get(offset++)&255).append(',');
    }
    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER);
   } else records.append(" mapFailed=true");
   GLES30.glDeleteSync(fences[slot]);fences[slot]=0;
   records.append(" mapNs=").append(System.nanoTime()-start).append('\n');
  }
  GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER,previous[0]);
 }
}
