package com.neurofusion.ai;
import android.opengl.*;
import java.nio.*;
import org.json.*;
final class GpuProbe {
 static JSONObject run() throws JSONException {
  EGLDisplay d=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);EGLContext c=EGL14.EGL_NO_CONTEXT;EGLSurface s=EGL14.EGL_NO_SURFACE;
  JSONObject j=new JSONObject();
  try{
   if(d==EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(d,new int[2],0,new int[2],0))throw new Exception("eglInitialize");
   int[] attrs={EGL14.EGL_RENDERABLE_TYPE,0x40,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_NONE};EGLConfig[] cfg=new EGLConfig[1];int[] cnt=new int[1];
   if(!EGL14.eglChooseConfig(d,attrs,0,cfg,0,1,cnt,0)||cnt[0]==0)throw new Exception("No GLES3 config");
   c=EGL14.eglCreateContext(d,cfg[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,3,EGL14.EGL_NONE},0);
   s=EGL14.eglCreatePbufferSurface(d,cfg[0],new int[]{EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE},0);
   if(c==EGL14.EGL_NO_CONTEXT||s==EGL14.EGL_NO_SURFACE||!EGL14.eglMakeCurrent(d,s,s,c))throw new Exception("EGL context");
   j.put("renderer",GLES31.glGetString(GLES31.GL_RENDERER)).put("version",GLES31.glGetString(GLES31.GL_VERSION));
   final int n=65536;int sh=GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER);GLES31.glShaderSource(sh,"#version 310 es\nlayout(local_size_x=64) in; layout(std430,binding=0) buffer Out{uint v[];}; void main(){uint i=gl_GlobalInvocationID.x;v[i]=3u*i+7u;}");
   GLES31.glCompileShader(sh);int[] ok=new int[1];GLES31.glGetShaderiv(sh,GLES31.GL_COMPILE_STATUS,ok,0);if(ok[0]==0)throw new Exception(GLES31.glGetShaderInfoLog(sh));
   int p=GLES31.glCreateProgram();GLES31.glAttachShader(p,sh);GLES31.glLinkProgram(p);GLES31.glGetProgramiv(p,GLES31.GL_LINK_STATUS,ok,0);if(ok[0]==0)throw new Exception(GLES31.glGetProgramInfoLog(p));
   int[] buffers=new int[1];GLES31.glGenBuffers(1,buffers,0);GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER,buffers[0]);GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER,n*4,null,GLES31.GL_DYNAMIC_READ);GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER,0,buffers[0]);GLES31.glUseProgram(p);GLES31.glFinish();
   long start=System.nanoTime();GLES31.glDispatchCompute(n/64,1,1);GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT);GLES31.glFinish();long ns=System.nanoTime()-start;
   if(GLES31.glGetError()!=GLES31.GL_NO_ERROR)throw new Exception("GLES compute error");
   Buffer b=GLES31.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER,0,n*4,GLES31.GL_MAP_READ_BIT);if(!(b instanceof ByteBuffer))throw new Exception("Map failed");IntBuffer ints=((ByteBuffer)b).order(ByteOrder.nativeOrder()).asIntBuffer();boolean valid=true;long checksum=0;for(int i=0;i<n;i++){int v=ints.get();valid&=v==3*i+7;checksum+=v;}valid &= GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER);
   GLES31.glDeleteBuffers(1,buffers,0);GLES31.glDeleteProgram(p);GLES31.glDeleteShader(sh);
   return j.put("status",valid?"validated_compute":"wrong_result").put("checksum",checksum).put("wall_ns_dispatch_and_sync",ns).put("elements",n);
  }catch(Exception e){return j.put("status","unavailable_or_error").put("details",e.toString());}
  finally{if(d!=EGL14.EGL_NO_DISPLAY){EGL14.eglMakeCurrent(d,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);if(s!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(d,s);if(c!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(d,c);EGL14.eglTerminate(d);}}
 }
}
