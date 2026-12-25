package com.neurofusion.ai;
import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.concurrent.*;
public final class MainActivity extends Activity {
 static { System.loadLibrary("neuroprobe"); }
 static native String nnapiProbe();
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 private TextView output;
 private Button run,share;
 private volatile String report="";
 @Override public void onCreate(Bundle b){super.onCreate(b);
  LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(24,36,24,24);root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(24+insets.getSystemWindowInsetLeft(),36+insets.getSystemWindowInsetTop(),24+insets.getSystemWindowInsetRight(),24+insets.getSystemWindowInsetBottom());return insets;});
  TextView title=new TextView(this);title.setText("NeuroFusion AI\nДиагностика устройства");title.setTextSize(24);root.addView(title);
  TextView note=new TextView(this);note.setText("Первый этап: проверка CPU, OpenGL ES и NNAPI. Не тест скорости LLM. NNAPI не доказывает физический NPU.");root.addView(note);
  run=new Button(this);run.setText("Начать тест");root.addView(run);
  share=new Button(this);share.setText("Поделиться отчётом JSON");share.setEnabled(false);root.addView(share);
  output=new TextView(this);output.setTextIsSelectable(true);output.setText("Готово к запуску");ScrollView scroll=new ScrollView(this);scroll.addView(output);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
  run.setOnClickListener(v->{run.setEnabled(false);share.setEnabled(false);output.setText("Выполняются проверки…");worker.execute(()->{String value=collect();runOnUiThread(()->{report=value;output.setText(value);run.setEnabled(true);share.setEnabled(true);});});});
  share.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report);startActivity(Intent.createChooser(i,"Отчёт NeuroFusion"));});
 }
 private JSONObject resources() throws JSONException {
  ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();am.getMemoryInfo(mi);PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
  return new JSONObject().put("total_ram_bytes",mi.totalMem).put("available_ram_bytes",mi.availMem).put("thermal_status",pm.getCurrentThermalStatus());
 }
 private String collect(){try {
  JSONObject j=new JSONObject();j.put("version","0.1-diagnostic").put("model",Build.MODEL).put("sdk",Build.VERSION.SDK_INT).put("hardware",Build.HARDWARE).put("abi",new JSONArray(Build.SUPPORTED_ABIS)).put("cores",Runtime.getRuntime().availableProcessors());
  if(Build.VERSION.SDK_INT>=31)j.put("soc",Build.SOC_MODEL).put("soc_manufacturer",Build.SOC_MANUFACTURER);
  j.put("before",resources());
  int[] a=new int[1<<20];CpuProbe.transform(a);long start=System.nanoTime();long actual=0;for(int trial=0;trial<20;trial++)actual+=CpuProbe.transform(a);long ns=System.nanoTime()-start;
  j.put("cpu",new JSONObject().put("validated",actual==20L*CpuProbe.expected(a.length)).put("checksum",actual).put("wall_ns_20_runs",ns).put("elements",a.length));
  j.put("gpu",GpuProbe.run());try{j.put("nnapi",new JSONObject(nnapiProbe()));}catch(Throwable e){j.put("nnapi",new JSONObject().put("status","error").put("details",e.toString()));}
  j.put("after",resources());return j.toString(2);
 } catch(Throwable e){return "{\"status\":\"error\",\"message\":"+JSONObject.quote(e.toString())+"}";}}
 @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
