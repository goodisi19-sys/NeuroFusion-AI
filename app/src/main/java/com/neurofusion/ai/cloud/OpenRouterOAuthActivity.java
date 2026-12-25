package com.neurofusion.ai.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import com.neurofusion.ai.NeuroUi;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Browser-authorized OAuth. No password/key/authorization code is passed to the caller. */
public final class OpenRouterOAuthActivity extends Activity {
    static final String EXTRA_AUTO_START="openrouter_setup_auto";
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Object guard=new Object();
    private OpenRouterPkce pending;
    private CloudKeyVault vault;
    private TextView status;
    private Button start,backup,cancel,submit;
    private EditText code;
    private boolean destroyed,starting,headless;
    private long generation;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setResult(RESULT_CANCELED);
        vault=new CloudKeyVault(this);
        NeuroUi ui=new NeuroUi(this);
        LinearLayout screen=ui.screen();ScrollView viewport=new ScrollView(this);viewport.setFillViewport(true);
        screen.addView(viewport,new LinearLayout.LayoutParams(-1,-1));LinearLayout root=ui.card();viewport.addView(root,new ScrollView.LayoutParams(-1,-2));
        root.addView(ui.title("Вход в OpenRouter"));
        root.addView(ui.body("В браузере выберите уже зарегистрированный аккаунт (например вход через GitHub), подтвердите создание ключа. Не покупайте кредиты и не подключайте BYOK. После авторизации вернитесь сюда."));
        status=ui.body("Ожидает подключения.");root.addView(status);
        start=ui.primary("Открыть безопасный вход");root.addView(start);
        start.setOnClickListener(v->confirmStart(false));
        backup=ui.secondary("Если браузер не вернул в приложение: одноразовый код");
        root.addView(backup);backup.setOnClickListener(v->confirmStart(true));
        code=ui.composer();code.setHint("Одноразовый код из браузера, не API-ключ");
        code.setSingleLine(true);code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2048)});code.setSaveEnabled(false);code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        code.setVisibility(View.GONE);root.addView(code);
        submit=ui.primary("Подтвердить одноразовый код");submit.setVisibility(View.GONE);root.addView(submit);submit.setOnClickListener(v->submitCode());
        cancel=ui.secondary("Отменить подключение");root.addView(cancel);cancel.setEnabled(false);cancel.setOnClickListener(v->stop(true));
        Button done=ui.secondary("Назад");root.addView(done);done.setOnClickListener(v->finish());
        setContentView(screen);screen.requestApplyInsets();
        // This extra is sent only by the internal setup screen after explicit user consent.
        // On process/rotation recovery never silently open a new OAuth page.
        if(b==null&&getIntent().getBooleanExtra(EXTRA_AUTO_START,false))start.post(()->begin(false));
    }
    private void confirmStart(boolean manualCode){
        if(vault.hasKey()){
            new AlertDialog.Builder(this).setTitle("Заменить сохранённый ключ?")
                .setMessage("Старый ключ останется в аккаунте OpenRouter, пока вы не отзовёте его на сайте.")
                .setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,w)->{stop(false);begin(manualCode);}).show();
        }else {stop(false);begin(manualCode);}
    }
    private boolean network(){
        try{
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);
            Network n=cm.getActiveNetwork();NetworkCapabilities cap=n==null?null:cm.getNetworkCapabilities(n);
            return cap!=null&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }catch(Exception e){return false;}
    }
    private void begin(boolean manualCode){
        if(!network()){status.setText("Нет подтверждённой сети. Проверьте интернет или VPN.");return;}
        final long ticket;
        synchronized(guard){
            if(destroyed||pending!=null||starting)return;
            starting=true;headless=manualCode;ticket=++generation;
        }
        code.setText("");code.setVisibility(View.GONE);submit.setVisibility(View.GONE);
        start.setEnabled(false);backup.setEnabled(!manualCode);cancel.setEnabled(true);
        status.setText("Открываем безопасный вход…");
        worker.execute(()->{
            final OpenRouterPkce session;
            try{session=manualCode?OpenRouterPkce.headless():new OpenRouterPkce();}
            catch(Exception e){
                synchronized(guard){if(destroyed||!starting||generation!=ticket)return;starting=false;}
                runOnUiThread(()->{
                    synchronized(guard){if(destroyed||pending!=null||starting||generation!=ticket)return;}
                    status.setText("Не удалось открыть локальный callback (IO_ERROR). Используйте запасной вход по одноразовому коду.");
                    start.setEnabled(true);backup.setEnabled(true);cancel.setEnabled(false);
                });return;
            }
            synchronized(guard){
                if(destroyed||!starting||generation!=ticket){session.close();return;}
                starting=false;pending=session;
            }
            runOnUiThread(()->{
                synchronized(guard){if(destroyed||pending!=session)return;}
                if(manualCode){
                    status.setText("Войдите в браузере. OpenRouter покажет одноразовый код: скопируйте его сюда в течение 10 минут. Это не API-ключ.");
                    code.setVisibility(View.VISIBLE);submit.setVisibility(View.VISIBLE);submit.setEnabled(true);
                    start.postDelayed(()->{synchronized(guard){if(destroyed||pending!=session||generation!=ticket||starting)return;}stop(false);status.setText("Время одноразового входа истекло (EXPIRED). Начните снова.");},OpenRouterPkce.TIMEOUT_MS);
                }else status.setText("Ожидаем подтверждение (до 10 минут). При странице 127.0.0.1 вернитесь в NeuroFusion AI.");
                try{
                    Intent i=new Intent(Intent.ACTION_VIEW,Uri.parse(session.authorizationUrl()));
                    i.addCategory(Intent.CATEGORY_BROWSABLE);startActivity(i);
                }catch(Exception e){stop(false);status.setText("Браузер не открылся (BROWSER_UNAVAILABLE). Проверьте браузер и повторите.");}
            });
            if(!manualCode){
                OpenRouterPkce.Result r=session.await(new OpenRouterOAuthHttps(),this::network);
                complete(session,ticket,r);
            }
        });
    }
    private void submitCode(){
        String value=code.getText().toString().trim();code.setText("");
        if(!value.matches("[-A-Za-z0-9._~+/=]{1,2048}")){
            status.setText("Неверный формат одноразового кода. Скопируйте код со страницы OpenRouter.");return;
        }
        final OpenRouterPkce session;final long ticket;
        synchronized(guard){
            if(destroyed||!headless||pending==null||starting)return;
            session=pending;ticket=generation;starting=true;
        }
        submit.setEnabled(false);backup.setEnabled(false);status.setText("Проверяем одноразовый код…");
        worker.execute(()->complete(session,ticket,session.exchangeHeadless(value,new OpenRouterOAuthHttps(),this::network)));
    }
    private void complete(OpenRouterPkce session,long ticket,OpenRouterPkce.Result result){
        final String text;final boolean saved;
        synchronized(guard){
            if(destroyed||pending!=session||generation!=ticket)return;
            starting=false;pending=null;
            session.close();
            if(result.code==OpenRouterPkce.Code.OK){
                boolean ok;
                try{vault.save(result.key());ok=true;}catch(Exception e){ok=false;}
                saved=ok;text=ok?"Ключ сохранён. Проверяем бесплатный доступ…":"Ключ не удалось сохранить (VAULT_ERROR). Проверьте созданные ключи на сайте OpenRouter.";
            }else{
                saved=false;text=message(result.code);
            }
        }
        runOnUiThread(()->{
            synchronized(guard){if(destroyed||pending!=null||starting||generation!=ticket)return;}
            code.setText("");code.setVisibility(View.GONE);submit.setVisibility(View.GONE);
            status.setText(text);start.setEnabled(true);backup.setEnabled(true);cancel.setEnabled(false);
            if(saved){setResult(RESULT_OK);finish();}
        });
    }
    private static String message(OpenRouterPkce.Code c){
        switch(c){
            case EXPIRED:return "Время входа истекло (EXPIRED). Повторите вход или используйте одноразовый код.";
            case INVALID_CALLBACK:return "Ответ браузера не подтверждён (INVALID_CALLBACK). Попробуйте одноразовый код.";
            case OFFLINE:return "Нет сети (OFFLINE). Проверьте интернет.";
            case EXCHANGE_FAILED:return "OpenRouter не подтвердил выдачу ключа (EXCHANGE_FAILED). Повторите вход в нужный аккаунт.";
            case CANCELLED:return "Подключение отменено (CANCELLED).";
            default:return "Локальное подключение не удалось (IO_ERROR). Попробуйте одноразовый код.";
        }
    }
    private void stop(boolean show){
        OpenRouterPkce session;
        synchronized(guard){session=pending;pending=null;starting=false;headless=false;generation++;}
        if(session!=null)session.close();
        code.setText("");code.setVisibility(View.GONE);submit.setVisibility(View.GONE);
        if(show)status.setText("Отменено. Если ключ уже создан на сайте, его можно отозвать в кабинете OpenRouter.");
        start.setEnabled(true);backup.setEnabled(true);cancel.setEnabled(false);
    }
    // Browser causes onStop; deliberately leave short-lived loopback/headless session alive.
    // Back/finish/rotation/process death cancels, without persisting verifier/state/code.
    @Override protected void onDestroy(){
        synchronized(guard){destroyed=true;}
        stop(false);worker.shutdownNow();super.onDestroy();
    }
}
