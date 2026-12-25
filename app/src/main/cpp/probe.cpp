#include <jni.h>
#include <android/NeuralNetworks.h>
#include <string>
#include <sstream>
#include <chrono>
#include <cmath>
#include <vector>
static std::string quote(const char* x){std::string r="\"";if(x)for(unsigned char c:std::string(x)){if(c=='"'||c=='\\')r+='\\';if(c>=32)r+=char(c);}return r+"\"";}
static int checkDevice(const ANeuralNetworksDevice* dev, bool& verified, long long& ns){
 ANeuralNetworksModel* m=nullptr;ANeuralNetworksCompilation* comp=nullptr;ANeuralNetworksExecution* exec=nullptr;
 int rc=0;uint32_t dims[]={256};ANeuralNetworksOperandType tensor{ANEURALNETWORKS_TENSOR_FLOAT32,1,dims,0,0};ANeuralNetworksOperandType scalar{ANEURALNETWORKS_INT32,0,nullptr,0,0};
 int32_t activation=0;uint32_t inputs[]={0,1},opInputs[]={0,1,2},outputs[]={3};bool supported=false;
 std::vector<float> a(256),b(256),result(256);for(int i=0;i<256;i++){a[i]=i;b[i]=float(2*i+7);}
 auto start=std::chrono::steady_clock::now();
 if((rc=ANeuralNetworksModel_create(&m)))goto done;
 if((rc=ANeuralNetworksModel_addOperand(m,&tensor)))goto done;
 if((rc=ANeuralNetworksModel_addOperand(m,&tensor)))goto done;
 if((rc=ANeuralNetworksModel_addOperand(m,&scalar)))goto done;
 if((rc=ANeuralNetworksModel_addOperand(m,&tensor)))goto done;
 if((rc=ANeuralNetworksModel_setOperandValue(m,2,&activation,sizeof(activation))))goto done;
 if((rc=ANeuralNetworksModel_addOperation(m,ANEURALNETWORKS_ADD,3,opInputs,1,outputs)))goto done;
 if((rc=ANeuralNetworksModel_identifyInputsAndOutputs(m,2,inputs,1,outputs)))goto done;
 if((rc=ANeuralNetworksModel_finish(m)))goto done;
 if((rc=ANeuralNetworksModel_getSupportedOperationsForDevices(m,&dev,1,&supported)))goto done;
 if(!supported){rc=-100;goto done;}
 if((rc=ANeuralNetworksCompilation_createForDevices(m,&dev,1,&comp)))goto done;
 if((rc=ANeuralNetworksCompilation_finish(comp)))goto done;
 if((rc=ANeuralNetworksExecution_create(comp,&exec)))goto done;
 if((rc=ANeuralNetworksExecution_setInput(exec,0,nullptr,a.data(),a.size()*sizeof(float))))goto done;
 if((rc=ANeuralNetworksExecution_setInput(exec,1,nullptr,b.data(),b.size()*sizeof(float))))goto done;
 if((rc=ANeuralNetworksExecution_setOutput(exec,0,nullptr,result.data(),result.size()*sizeof(float))))goto done;
 start=std::chrono::steady_clock::now();rc=ANeuralNetworksExecution_compute(exec);ns=std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now()-start).count();
 if(!rc){verified=true;for(int i=0;i<256;i++)if(!std::isfinite(result[i])||result[i]!=float(3*i+7))verified=false;}
 done:
 if(exec)ANeuralNetworksExecution_free(exec);
 if(comp)ANeuralNetworksCompilation_free(comp);
 if(m)ANeuralNetworksModel_free(m);
 return rc;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_neurofusion_ai_MainActivity_nnapiProbe(JNIEnv* e,jclass){
 uint32_t count=0;int rc=ANeuralNetworks_getDeviceCount(&count);std::ostringstream o;o<<"{\"enumeration_rc\":"<<rc<<",\"hardware_npu_proven\":false,\"system_cpu_fallback\":false,\"devices\":[";
 bool first=true;for(uint32_t i=0;rc==0&&i<count;i++){ANeuralNetworksDevice* d=nullptr;if(ANeuralNetworks_getDevice(i,&d)!=0)continue;const char* name=nullptr;const char* version=nullptr;int32_t type=0;ANeuralNetworksDevice_getName(d,&name);ANeuralNetworksDevice_getVersion(d,&version);ANeuralNetworksDevice_getType(d,&type);
 if(!first)o<<",";first=false;o<<"{\"name\":"<<quote(name)<<",\"driver\":"<<quote(version)<<",\"type\":"<<type;
 if(type==ANEURALNETWORKS_DEVICE_ACCELERATOR){bool valid=false;long long ns=0;int test=checkDevice(d,valid,ns);o<<",\"status\":\""<<(test==0?(valid?"driver_compute_validated":"wrong_result"):"unsupported_or_error")<<"\",\"rc\":"<<test<<",\"wall_ns\":"<<ns;}else o<<",\"status\":\"not_accelerator\"";
 o<<"}";}
 o<<"],\"note\":\"Explicit single accelerator driver, vendor internal delegation not proven; NNAPI deprecated on Android 15.\"}";return e->NewStringUTF(o.str().c_str());
}

#include <dlfcn.h>
#include <cstdint>
static jlong nf_counter(const char* lib,const char* sym){
 void* h=dlopen(lib,RTLD_NOW|RTLD_NOLOAD);if(!h)return -1;
 using getter=uint64_t(*)(); auto fn=reinterpret_cast<getter>(dlsym(h,sym));
 jlong result=fn?static_cast<jlong>(fn()):-1;dlclose(h);return result;
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_neurofusion_ai_ChatActivity_gpuCounters(JNIEnv* env,jobject){
 const jlong values[3]={nf_counter("libggml-opencl.so","nf_opencl_gpu_enqueues"),nf_counter("libggml-opencl.so","nf_opencl_gpu_syncs"),nf_counter("libggml-base.so","nf_sched_opencl_splits")};
 auto a=env->NewLongArray(3);if(a)env->SetLongArrayRegion(a,0,3,values);return a;
}
