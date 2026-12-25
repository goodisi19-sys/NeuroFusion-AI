package com.neurofusion.ai.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.SystemClock;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import com.neurofusion.ai.NeuroUi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Manual, isolated cloud screen. Local chat/diagnostic are never routed here automatically. */
public final class CloudActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private OpenRouterClient client;
    private CloudKeyVault vault;
    private CheckBox enable,noByok;
    private EditText key,prompt;
    private Button save,delete,refresh,send,cancel,oauth;
    private Spinner selector;
    private TextView status,answer;
    private List<String> models=Collections.emptyList();
    private boolean busy,closed;
    private NeuroUi ui;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        client=new OpenRouterClient(SystemClock::elapsedRealtime,new OpenRouterHttps(),new PersistentCloudLedger(this));
        vault=new CloudKeyVault(this);
        ui=new NeuroUi(this);
        LinearLayout screen=ui.screen();
        ScrollView viewport=new ScrollView(this);
        viewport.setFillViewport(true);
        screen.addView(viewport,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout root=ui.card();
        viewport.addView(root,new ScrollView.LayoutParams(-1,-2));
        root.addView(ui.title("Облачный режим"));
        root.addView(ui.caption("OpenRouter  ·  Только вручную"));
        TextView note=ui.body("По умолчанию отключён. Только выбранные :free модели с подтверждённым нулевым тарифом. " +
                "Сервис и его поставщики получают отправленный вами текст; не отправляйте личные данные. Нулевые списания проверяются по ответу, не обещаны заранее.");root.addView(note);
        enable=new CheckBox(this);enable.setText("Разрешить облако и получение бесплатного каталога на этом экране");root.addView(enable);
        noByok=new CheckBox(this);noByok.setText("Подтверждаю: бесплатный аккаунт OpenRouter, без BYOK (сторонних ключей)");root.addView(noByok);
        oauth=button(root,"Подключить OpenRouter через браузер",()->startActivity(new android.content.Intent(this,OpenRouterOAuthActivity.class)));
        key=ui.composer();key.setHint("Ручной API-ключ (если вход недоступен)");key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        key.setSaveEnabled(false);root.addView(key);
        LinearLayout keyRow=ui.row();root.addView(keyRow);
        save=button(keyRow,"Сохранить ключ",()->{
            String value=key.getText().toString().trim();key.setText("");
            if(!OpenRouterClient.validApiKey(value)){show("Неверный формат ключа");return;}
            try{
                vault.save(value);client.setEnabled(false,false);enable.setChecked(false);models=Collections.emptyList();
                updateModels();show("Ключ зашифрован Android Keystore");
            }catch(Exception e){show("Не удалось сохранить ключ");}
            updateControls();
        });
        delete=button(keyRow,"Удалить ключ",()->{
            try{client.setEnabled(false,false);enable.setChecked(false);vault.delete();show("Ключ удалён");}
            catch(Exception e){show("Ошибка удаления ключа");}
            updateControls();
        });
        refresh=button(root,"Обновить список бесплатных моделей",this::refreshModels);
        selector=new Spinner(this);selector.setSaveEnabled(false);root.addView(selector);
        prompt=ui.composer();prompt.setHint("Один запрос (история не передаётся)");prompt.setMaxLines(3);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1600)});prompt.setSaveEnabled(false);root.addView(prompt);
        LinearLayout row=ui.row();root.addView(row);
        send=button(row,"Отправить в облако",()->{
            if(!enable.isChecked() || !noByok.isChecked() || !network() || models.isEmpty() || !vault.hasKey()){
                show("Включите облако, подтвердите аккаунт и обновите каталог");return;}
            String text=prompt.getText().toString().trim();
            Object sel=selector.getSelectedItem();
            if(text.isEmpty() || sel==null){show("Введите запрос и выберите модель");return;}
            String model=sel.toString();
            new AlertDialog.Builder(this).setTitle("Передать запрос OpenRouter?")
                    .setMessage("Модель: "+model+"\nБудет отправлен только этот текст:\n"+text+"\n\nНе будет перехода на платную модель или повторной попытки.")
                    .setNegativeButton("Нет",null).setPositiveButton("Отправить",(d,w)->{
                        if(!enable.isChecked() || !noByok.isChecked() || !network())return;
                        runTask(()->{
                            OpenRouterClient.Result<String> r;
                            try{
                                CloudKeyVault.Credential cred=vault.read();
                                r=client.send(model,text,cred.key,cred.accountRef,true,true);
                            }catch(Exception e){r=null;}
                            OpenRouterClient.Result<String> result=r;
                            runOnUiThread(()->{
                                if(closed || !enable.isChecked())return;
                                if(result==null)show("Не удалось открыть ключ");
                                else {
                                    show(message(result.code));
                                    if(result.code==OpenRouterClient.Code.OK)answer.setText(result.value);
                                }
                            });
                        });
                    }).show();
        });
        cancel=button(row,"Стоп",()->{client.setEnabled(false,false);enable.setChecked(false);show("Отменяем запрос… Стоимость уже отправленного вызова может быть неизвестна.");});
        status=ui.body("Облако отключено. Ключ: "+(vault.hasKey()?"сохранён":"отсутствует"));status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(status);
        answer=ui.body("");answer.setTextIsSelectable(true);answer.setSaveEnabled(false);answer.setTextSize(16);root.addView(answer);
        enable.setOnCheckedChangeListener((buttonView,v)->{
            if(v && busy){enable.setChecked(false);return;}
            boolean active=v && network();client.setEnabled(active,network());
            if(!active){models=Collections.emptyList();updateModels();show(v?"Нет доступной сети":"Облако отключено");}
            else {show("Разрешены ручные запросы. Получаем список бесплатных моделей.");refreshModels();}
            updateControls();
        });
        noByok.setOnCheckedChangeListener((buttonView,v)->{if(!v && busy){client.setEnabled(false,false);enable.setChecked(false);}updateControls();});
        updateModels();setContentView(screen);screen.requestApplyInsets();updateControls();
    }
    private Button button(LinearLayout parent,String text,Runnable run){
        Button b=(text.equals("Отправить в облако") || text.startsWith("Подключить OpenRouter"))?ui.primary(text):ui.secondary(text);parent.addView(b,parent.getOrientation()==LinearLayout.HORIZONTAL?
                new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2));b.setOnClickListener(v->run.run());return b;
    }
    private boolean network() {
        try {
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);
            Network n=cm.getActiveNetwork();NetworkCapabilities cap=n==null?null:cm.getNetworkCapabilities(n);
            return cap!=null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }catch(Exception e){return false;}
    }
    private void refreshModels(){
            if(!enable.isChecked() || !network()) {show("Нет разрешения или сети");return;}
            runTask(()->{
                OpenRouterClient.Result<List<String>> r=client.refreshCatalog(true);
                runOnUiThread(()->{
                    if(closed)return;
                    models=r.code==OpenRouterClient.Code.OK && enable.isChecked()?r.value:Collections.emptyList();
                    updateModels();
                    show(r.code==OpenRouterClient.Code.OK?"Подтверждены тарифы: "+models.size()+" моделей. Каталог действует 5 мин.":message(r.code));
                    updateControls();
                });
            });
    }
    private void updateModels(){
        ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,new ArrayList<>(models));
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);selector.setAdapter(a);
        String chosen=FreeModelSelector.choose(models,null);
        if(chosen!=null)selector.setSelection(models.indexOf(chosen));
    }
    private void show(String text){status.setText(text);}
    private void updateControls(){
        if(closed)return;
        oauth.setEnabled(!busy);save.setEnabled(!busy);delete.setEnabled(!busy && vault.hasKey());key.setEnabled(!busy);
        selector.setEnabled(!busy);refresh.setEnabled(!busy && enable.isChecked());
        send.setEnabled(!busy && enable.isChecked() && noByok.isChecked() && !models.isEmpty() && vault.hasKey());
        cancel.setEnabled(busy);
    }
    private void runTask(Runnable work){
        if(busy || closed)return;busy=true;updateControls();show("Запрос…");
        worker.execute(()->{
            try{work.run();}catch(RuntimeException e){runOnUiThread(()->{if(!closed)show("Операция остановлена");});}
            finally{runOnUiThread(()->{if(!closed){busy=false;updateControls();}});}
        });
    }
    private static String message(OpenRouterClient.Code code) {
        switch(code){
            case OK:return "Ответ получен; API сообщил стоимость 0 и не-BYOK.";
            case OFFLINE:return "Облако отключено.";
            case NO_CONSENT:return "Нет разрешения на передачу запроса.";
            case CANCELLED:return "Отменено.";
            case BUSY:return "Предыдущая операция ещё выполняется.";
            case NO_KEY:return "Введите API-ключ в настройках облака.";
            case CATALOG_STALE:return "Выберите модель из свежего каталога.";
            case MODEL_NOT_ALLOWED:return "Модель не разрешена.";
            case INVALID_REQUEST:return "Проверьте длину запроса.";
            case FREE_ACCOUNT_UNVERIFIED:return "Бесплатный аккаунт без BYOK не подтверждён.";
            case QUOTA_EMPTY:return "Бесплатная квота исчерпана.";
            case QUOTA_UNKNOWN:return "Бесплатную квоту подтвердить не удалось.";
            case LIMIT:return "Ограничение частоты. Подождите.";
            case BILLING_BLOCKED:
            case BILLING_UNVERIFIED:return "Облако заблокировано: стоимость или статус биллинга не подтверждены. Проверьте аккаунт OpenRouter.";
            case RATE_LIMITED:return "Лимит OpenRouter. Автоповтора нет.";
            case REDIRECT_DENIED:return "Переадресация запрещена.";
            case NETWORK_ERROR:return "Сеть недоступна или ответ не проверен.";
            case POLICY_DENIED:return "Запрос не разрешён политикой безопасности.";
            default:return "Ответ сервера не принят. Повтор автоматически не выполняется.";
        }
    }
    @Override protected void onResume(){
        super.onResume();if(status!=null && !busy){show("Облако отключено. Ключ: "+(vault.hasKey()?"сохранён":"отсутствует"));updateControls();}
    }
    @Override protected void onStop(){
        client.setEnabled(false,false);enable.setChecked(false);noByok.setChecked(false);key.setText("");
        super.onStop();
    }
    @Override protected void onDestroy(){
        closed=true;client.setEnabled(false,false);worker.shutdownNow();super.onDestroy();
    }
}
