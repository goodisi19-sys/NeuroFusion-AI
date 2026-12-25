package com.neurofusion.ai.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Browser-authorized OAuth. Never accepts credentials from user or from intent extras.
 * Browser handoff may background this activity; process death cancels unfinished flow.
 */
public final class OpenRouterOAuthActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Object guard=new Object();
    private OpenRouterPkce pending;
    private CloudKeyVault vault;
    private TextView status;
    private Button start,cancel;
    private boolean destroyed,starting;
    private long generation;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        vault=new CloudKeyVault(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(24,36,24,24);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(24+i.getSystemWindowInsetLeft(),36+i.getSystemWindowInsetTop(),
                24+i.getSystemWindowInsetRight(),24+i.getSystemWindowInsetBottom());return i;});
        TextView title=new TextView(this);title.setText("Подключить OpenRouter");title.setTextSize(24);root.addView(title);
        TextView note=new TextView(this);note.setText(
            "Откроется сайт OpenRouter. Войдите в бесплатный аккаунт и подтвердите создание ключа без оплаты и без сторонних BYOK-ключей. "+
            "Приложение не видит ваш пароль. Ключ хранится зашифрованным. Перед каждым облачным запросом проверяются тарифы и квота; "+
            "подключение ключа не разрешает передачу запросов. При сомнении облако не используется.");root.addView(note);
        status=new TextView(this);status.setText(vault.hasKey()?"Ключ уже сохранён.":"Облако не подключено.");root.addView(status);
        start=new Button(this);start.setText("Войти через браузер");root.addView(start);
        start.setOnClickListener(v->{
            if(vault.hasKey()){
                new AlertDialog.Builder(this).setTitle("Заменить сохранённый ключ?")
                    .setMessage("Прежний ключ останется в аккаунте OpenRouter, пока вы не отзовёте его на сайте.")
                    .setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,w)->begin()).show();
            }else begin();
        });
        cancel=new Button(this);cancel.setText("Отменить подключение");root.addView(cancel);cancel.setEnabled(false);
        cancel.setOnClickListener(v->stop(true));
        Button done=new Button(this);done.setText("Назад");root.addView(done);done.setOnClickListener(v->finish());
        setContentView(root);
    }
    private boolean network(){
        try{
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);
            Network n=cm.getActiveNetwork();NetworkCapabilities cap=n==null?null:cm.getNetworkCapabilities(n);
            return cap!=null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                  cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }catch(Exception e){return false;}
    }
    private void begin(){
        if(!network()){status.setText("Нет доступной сети. Локальный режим работает без подключения.");return;}
        final long ticket;
        synchronized(guard){
            if(destroyed || pending!=null || starting)return;
            starting=true;ticket=++generation;
        }
        start.setEnabled(false);cancel.setEnabled(true);
        status.setText("Открываем безопасный вход…");
        worker.execute(()->{
            final OpenRouterPkce session;
            try{session=new OpenRouterPkce();}
            catch(Exception e){
                synchronized(guard){if(destroyed || !starting || generation!=ticket)return;starting=false;}
                runOnUiThread(()->{
                    synchronized(guard){if(destroyed || pending!=null || starting || generation!=ticket)return;}
                    status.setText("Не удалось открыть локальный callback. Используйте ручной ввод ключа.");
                    start.setEnabled(true);cancel.setEnabled(false);
                });return;
            }
            synchronized(guard){
                if(destroyed || !starting || generation!=ticket){session.close();return;}
                starting=false;pending=session;
            }
            runOnUiThread(()->{
                synchronized(guard){if(destroyed || pending!=session)return;}
                status.setText("Ожидаем подтверждение в браузере (до 3 минут). Вернитесь после авторизации.");
                try{
                    Intent i=new Intent(Intent.ACTION_VIEW,Uri.parse(session.authorizationUrl()));
                    i.addCategory(Intent.CATEGORY_BROWSABLE);startActivity(i);
                }catch(Exception e){stop(false);status.setText("Браузер не открылся. Используйте ручной ввод ключа.");}
            });
            OpenRouterPkce.Result r=session.await(new OpenRouterOAuthHttps(),this::network);
            final String message;
            synchronized(guard){
                if(destroyed || pending!=session)return;
                if(r.code==OpenRouterPkce.Code.OK){
                    String m;
                    try{vault.save(r.key());m="Ключ сохранён в Android Keystore. Бесплатная квота и тарифы будут проверены перед запросом.";}
                    catch(Exception e){m="Ключ не удалось сохранить. Проверьте созданные ключи на сайте OpenRouter.";}
                    message=m;
                }else {
                    message=r.code==OpenRouterPkce.Code.EXPIRED?"Время ожидания истекло. Попробуйте снова или введите ключ вручную.":
                        r.code==OpenRouterPkce.Code.OFFLINE?"Нет сети. Подключение прекращено.":
                        "Подключение не подтверждено. Можно повторить вручную или ввести ключ.";
                }
                pending=null;
            }
            runOnUiThread(()->{
                synchronized(guard){if(destroyed || pending!=null || starting || generation!=ticket)return;}
                status.setText(message);start.setEnabled(true);cancel.setEnabled(false);
            });
        });
    }
    private void stop(boolean show){
        OpenRouterPkce session;
        synchronized(guard){session=pending;pending=null;starting=false;generation++;}
        if(session!=null)session.close();
        if(show)status.setText("Отменено. Если ключ уже создан на сайте, его можно отозвать в кабинете OpenRouter.");
        start.setEnabled(true);cancel.setEnabled(false);
    }
    // Browser causes onStop; deliberately leave short-lived loopback session alive.
    // Back/finish/rotation/process death cancels, without persisting verifier/state.
    @Override protected void onDestroy(){
        synchronized(guard){destroyed=true;}
        stop(false);worker.shutdownNow();super.onDestroy();
    }
}
