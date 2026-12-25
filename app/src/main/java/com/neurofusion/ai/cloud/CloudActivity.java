package com.neurofusion.ai.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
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

/** Guided OpenRouter setup. Metadata consent is account-scoped, never consent to a prompt. */
public final class CloudActivity extends Activity {
    private static final int CONNECT_REQUEST=301;
    private static final String CONSENT_ACCOUNT="setup_account";
    private static volatile String revokedAccount;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private OpenRouterClient client;
    private CloudKeyVault vault;
    private SharedPreferences prefs;
    private EditText key,prompt;
    private Button connect,refresh,send,cancel,advancedButton,save,delete,reconnect,disconnect;
    private LinearLayout advanced;
    private Spinner selector;
    private TextView status,answer,modelLabel;
    private List<String> models=Collections.emptyList();
    private String selectedModel,verifiedAccount;
    private boolean busy,closed,foreground,ready,pendingOAuthConsent,autoCheck=true,pendingPromptPreview,setupRevoked;
    private long epoch;
    private NeuroUi ui;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        pendingOAuthConsent=b!=null&&b.getBoolean("pendingSetupConsent",false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        client=AndroidCloudClient.create(this);
        vault=new CloudKeyVault(this);
        prefs=getSharedPreferences("cloud_setup",MODE_PRIVATE);
        ui=new NeuroUi(this);
        LinearLayout screen=ui.screen();
        ScrollView viewport=new ScrollView(this);viewport.setFillViewport(true);screen.addView(viewport,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout root=ui.card();viewport.addView(root,new ScrollView.LayoutParams(-1,-2));
        root.addView(ui.title("Облачная помощь"));
        root.addView(ui.caption("OpenRouter · Бесплатные модели · Подтверждение каждого запроса"));
        root.addView(ui.body("Войдите в свой аккаунт OpenRouter через браузер. Приложение само проверит доступ, квоту и выберет доступную бесплатную модель. Локальный чат по умолчанию остаётся офлайн."));
        connect=primary(root,"Подключить бесплатно",this::setupConsent);
        status=ui.body(vault.hasKey()?"Ключ сохранён. Необходимо проверить подключение.":"Не подключено.");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(status);
        modelLabel=ui.caption("Модель пока не выбрана");root.addView(modelLabel);
        refresh=secondary(root,"Проверить заново",()->{if(hasSetupConsent())verifySetup(false);else setupConsent();});
        prompt=ui.composer();prompt.setHint("Ваш запрос (только этот текст будет передан после подтверждения)");prompt.setMaxLines(3);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1600)});prompt.setSaveEnabled(false);root.addView(prompt);
        LinearLayout row=ui.row();root.addView(row);
        send=primary(row,"Отправить",this::preparePrompt);
        cancel=secondary(row,"Стоп",()->{invalidate();show("Отменяем операцию. Если запрос уже отправлен, стоимость может быть неизвестна.");});
        answer=ui.body("");answer.setTextIsSelectable(true);answer.setSaveEnabled(false);answer.setTextSize(16);root.addView(answer);
        secondary(root,"Копировать ответ",()->{
            String text=answer.getText().toString();if(text.isEmpty())return;
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("Ответ ИИ",text));
            Toast.makeText(this,"Ответ скопирован",Toast.LENGTH_SHORT).show();
        }).setContentDescription("Копировать ответ ИИ");
        advancedButton=secondary(root,"Дополнительные настройки",()->advanced.setVisibility(advanced.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        advanced=new LinearLayout(this);advanced.setOrientation(LinearLayout.VERTICAL);advanced.setVisibility(View.GONE);root.addView(advanced);
        advanced.addView(ui.caption("Выбор модели (необязательно; по умолчанию автоматически)"));
        selector=new Spinner(this);selector.setSaveEnabled(false);advanced.addView(selector);
        selector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            @Override public void onNothingSelected(AdapterView<?> p){}
            @Override public void onItemSelected(AdapterView<?> p,View v,int pos,long id){
                if(pos>=0&&pos<models.size()){selectedModel=models.get(pos);updateModelLabel();}
            }
        });
        reconnect=secondary(advanced,"Переподключить аккаунт",()->new AlertDialog.Builder(this).setTitle("Заменить ключ?")
            .setMessage("Прежний ключ останется в аккаунте OpenRouter, пока вы не отзовёте его на сайте.")
            .setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,w)->requestSetup(true)).show());
        key=ui.composer();key.setHint("Ручной API-ключ (запасной способ)");key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);advanced.addView(key);
        LinearLayout keyRow=ui.row();advanced.addView(keyRow);
        save=secondary(keyRow,"Сохранить ключ",this::saveManual);
        delete=secondary(keyRow,"Удалить ключ",()->new AlertDialog.Builder(this).setTitle("Удалить локальный ключ?")
            .setMessage("Ключ будет удалён с этого устройства, но не отозван на сайте OpenRouter.")
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(d,w)->deleteKey()).show());
        disconnect=secondary(advanced,"Отключить проверку при входе",()->{
            invalidate();setupRevoked=true;autoCheck=false;revokedAccount=vault.accountRef();
            if(prefs.edit().remove(CONSENT_ACCOUNT).commit())show("Автоматическая проверка отключена. Ключ сохранён.");
            else show("Не удалось сохранить отключение. Для защиты удалите локальный ключ.");
        });
        updateModels();setContentView(screen);screen.requestApplyInsets();updateControls();
    }
    private Button primary(LinearLayout parent,String text,Runnable run){return button(parent,ui.primary(text),run);}
    private Button secondary(LinearLayout parent,String text,Runnable run){return button(parent,ui.secondary(text),run);}
    private Button button(LinearLayout parent,Button b,Runnable run){
        parent.addView(b,parent.getOrientation()==LinearLayout.HORIZONTAL?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2));
        b.setOnClickListener(v->run.run());return b;
    }
    private boolean network() {
        try {
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);
            Network n=cm.getActiveNetwork();NetworkCapabilities cap=n==null?null:cm.getNetworkCapabilities(n);
            return cap!=null&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }catch(Exception e){return false;}
    }
    /** Metadata-only consent for the exact encrypted-account reference; not prompt permission. */
    public static boolean hasSavedSetupConsent(android.content.Context context,CloudKeyVault vault){
        String ref=vault.accountRef();return ref!=null&&!ref.equals(revokedAccount)&&ref.equals(context.getApplicationContext().getSharedPreferences("cloud_setup",MODE_PRIVATE).getString(CONSENT_ACCOUNT,null));
    }
    private boolean hasSetupConsent(){return !setupRevoked&&hasSavedSetupConsent(this,vault);}
    private boolean rememberSetup(){
        String ref=vault.accountRef();boolean saved=ref!=null&&prefs.edit().putString(CONSENT_ACCOUNT,ref).commit();if(saved){setupRevoked=false;revokedAccount=null;}return saved;
    }
    private void setupConsent(){
        if(busy)return;
        if(vault.hasKey()&&hasSetupConsent()){verifySetup(false);return;}
        requestSetup(false);
    }
    private void requestSetup(boolean replace){
        if(busy||!foreground)return;
        if(!network()){show("Нет подтверждённой сети. Проверьте интернет или VPN.");return;}
        new AlertDialog.Builder(this).setTitle("Подключить бесплатный OpenRouter?")
            .setMessage("Подтверждаю, что использую бесплатный аккаунт без сторонних BYOK-ключей. "+
                "Разрешаю проверку API-ключа, бесплатной квоты и публичного каталога на OpenRouter при подключении, новом входе на этот экран и в гибридном режиме (Авто/Облачная помощь). "+
                "Это НЕ разрешение на передачу текста диалога, истории или файлов. Каждый запрос подтверждается отдельно.")
            .setNegativeButton("Отмена",null).setPositiveButton("Подключить",(d,w)->{
                if(!foreground||!network())return;
                if(vault.hasKey()&&!replace){
                    if(!rememberSetup()){show("Не удалось сохранить разрешение.");return;}
                    verifySetup(false);
                }else {
                    pendingOAuthConsent=true;
                    Intent i=new Intent(this,OpenRouterOAuthActivity.class).putExtra(OpenRouterOAuthActivity.EXTRA_AUTO_START,true);
                    try{startActivityForResult(i,CONNECT_REQUEST);}catch(Exception e){pendingOAuthConsent=false;show("Не удалось открыть вход в аккаунт.");}
                }
            }).show();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=CONNECT_REQUEST)return;
        boolean consent=pendingOAuthConsent;pendingOAuthConsent=false;
        if(resultCode==RESULT_OK&&consent&&vault.hasKey()){
            if(rememberSetup()){autoCheck=true;show("Ключ сохранён. Проверяем бесплатный доступ…");if(foreground&&!busy){autoCheck=false;verifySetup(false);}}
            else {autoCheck=false;show("Ключ сохранён, но разрешение на проверку не сохранено. Нажмите «Проверить».");}
        }else {autoCheck=false;show(vault.hasKey()?"Вход отменён. Прежний ключ сохранён.":"Подключение не завершено. Попробуйте ещё раз.");}
        updateControls();
    }
    private void saveManual(){
        if(busy)return;
        String value=key.getText().toString().trim();key.setText("");
        if(!OpenRouterClient.validApiKey(value)){show("Неверный формат API-ключа.");return;}
        try{
            invalidate();prefs.edit().remove(CONSENT_ACCOUNT).commit();vault.save(value);
            show("Ключ зашифрован Android Keystore. Нажмите «Подключить» для проверки.");updateControls();
        }catch(Exception e){show("Не удалось сохранить ключ.");}
    }
    private void deleteKey(){
        try{
            invalidate();prefs.edit().remove(CONSENT_ACCOUNT).commit();vault.delete();show("Ключ удалён с устройства.");
        }catch(Exception e){show("Ошибка удаления ключа.");}
        updateControls();
    }
    /** No prompt is ever included; send() independently verifies metadata and settles usage. */
    private void verifySetup(boolean offerSend){
        if(busy||closed||!foreground)return;
        if(!hasSetupConsent()){show("Сначала подтвердите подключение.");return;}
        if(!network()){show("Нет подтверждённой сети.");return;}
        autoCheck=false;invalidate();client.setEnabled(true,true);
        final String ref=vault.accountRef();final long ticket=epoch;
        runTask("Проверяем бесплатный аккаунт и каталог…",()->{
            OpenRouterClient.Result<Integer> account=null;OpenRouterClient.Result<List<String>> catalog=null;
            try{
                CloudKeyVault.Credential cred=vault.read();
                if(!ref.equals(cred.accountRef))throw new IllegalStateException("Account changed");
                account=client.verifyFreeAccount(cred.key,cred.accountRef,true,true);
                if(account.code==OpenRouterClient.Code.OK)catalog=client.refreshCatalog(true);
            }catch(Exception e){/* no credentials/errors logged */}
            final OpenRouterClient.Result<Integer> checked=account;
            final OpenRouterClient.Result<List<String>> listed=catalog;
            runOnUiThread(()->{
                if(closed||!foreground||ticket!=epoch)return;
                if(!ref.equals(vault.accountRef())||!hasSetupConsent()){invalidate();show("Подключение изменилось. Нажмите «Проверить».");return;}
                if(checked==null){invalidate();show("Ключ не удалось открыть. Переподключите аккаунт.");return;}
                if(checked.code!=OpenRouterClient.Code.OK){invalidate();show(message(checked.code));return;}
                if(listed==null||listed.code!=OpenRouterClient.Code.OK){invalidate();show(listed==null?"Каталог не получен.":message(listed.code));return;}
                models=listed.value;
                List<FreeModelCapabilities> eligible=FreeModelCapabilities.rank(client.freshCapabilities(),ZeroCostPolicy.MAX_INPUT_UTF8_BYTES+ZeroCostPolicy.MAX_OUTPUT_TOKENS+64,ZeroCostPolicy.MAX_OUTPUT_TOKENS,null);
                selectedModel=eligible.isEmpty()?FreeModelSelector.choose(models,null):eligible.get(0).id;
                if(selectedModel==null){invalidate();show("В каталоге нет модели, подтвердившей нулевой тариф и все ограничения. Платная замена запрещена.");return;}
                verifiedAccount=ref;ready=true;updateModels();
                show("Подключено. Бесплатная квота на момент проверки: "+checked.value+" запросов. Модель выбрана автоматически. Возможности заявлены поставщиком, рейтинг качества не измерен.");
                updateControls();
                // This was an explicit send button action, but still requires the separate preview dialog.
                if(offerSend)pendingPromptPreview=true;
            });
        });
    }
    private void updateModels(){
        List<String> labels=new ArrayList<>();
        java.util.Map<String,FreeModelCapabilities> caps=new java.util.HashMap<>();
        for(FreeModelCapabilities item:client.freshCapabilities())caps.put(item.id,item);
        for(String id:models){
            FreeModelCapabilities item=caps.get(id);
            String label=id;
            if(item!=null)label+=" · контекст "+(item.contextTokens>0?Integer.toString(item.contextTokens):"?")+" · ответ "+(item.maxCompletionTokens>0?Integer.toString(item.maxCompletionTokens):"?");
            labels.add(label);
        }
        String desired=selectedModel;
        ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);selector.setAdapter(a);
        if(desired!=null&&models.contains(desired)){selectedModel=desired;selector.setSelection(models.indexOf(desired));}
        updateModelLabel();
    }
    private void updateModelLabel(){
        String label=selectedModel==null?"Модель не выбрана":"Бесплатная модель: "+selectedModel;
        if(selectedModel!=null)for(FreeModelCapabilities item:client.freshCapabilities())if(item.id.equals(selectedModel)){
            label+=" · заявленный контекст "+(item.contextTokens>0?Integer.toString(item.contextTokens):"?")+" · ответ "+(item.maxCompletionTokens>0?Integer.toString(item.maxCompletionTokens):"?");break;
        }
        modelLabel.setText(label);
    }
    private boolean canSend(){
        return ready&&foreground&&!busy&&hasSetupConsent()&&verifiedAccount!=null&&verifiedAccount.equals(vault.accountRef())&&selectedModel!=null;
    }
    private void preparePrompt(){
        if(!canSend()){show("Сначала проверьте бесплатное подключение.");return;}
        if(prompt.getText().toString().trim().isEmpty()){show("Введите запрос.");return;}
        if(!client.isFreshFreeModel(selectedModel)){verifySetup(true);return;}
        confirmPrompt();
    }
    private void confirmPrompt(){
        if(!canSend()||!network())return;
        final String text=prompt.getText().toString().trim(),model=selectedModel,ref=verifiedAccount;
        if(text.isEmpty()||!client.isFreshFreeModel(model)){show("Каталог устарел. Проверьте подключение.");return;}
        int required=text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length+ZeroCostPolicy.MAX_OUTPUT_TOKENS+64;
        for(FreeModelCapabilities item:client.freshCapabilities())if(item.id.equals(model)&&((item.contextTokens>0&&item.contextTokens<required)||(item.maxCompletionTokens>0&&item.maxCompletionTokens<ZeroCostPolicy.MAX_OUTPUT_TOKENS))){
            show("Заявленная ёмкость этой модели недостаточна. Выберите другую бесплатную модель.");return;
        }
        new AlertDialog.Builder(this).setTitle("Передать только этот запрос?")
            .setMessage("OpenRouter · "+model+"\n\n"+text+"\n\nНе передаётся история или файлы; платной замены и автоматического повтора нет.")
            .setNegativeButton("Нет",null).setPositiveButton("Отправить",(d,w)->{
                if(!canSend()||!network()||!model.equals(selectedModel)||!ref.equals(vault.accountRef()))return;
                final long ticket=epoch;
                runTask("Отправляем подтверждённый запрос…",()->{
                    OpenRouterClient.Result<String> r;
                    try{
                        CloudKeyVault.Credential cred=vault.read();
                        if(!ref.equals(cred.accountRef))return;
                        r=client.send(model,text,cred.key,cred.accountRef,true,true);
                    }catch(Exception e){r=null;}
                    final OpenRouterClient.Result<String> result=r;
                    runOnUiThread(()->{
                        if(closed||!foreground||ticket!=epoch)return;
                        if(result==null){invalidate();show("Ключ недоступен. Переподключите аккаунт.");}
                        else if(result.code==OpenRouterClient.Code.OK){show(message(result.code));answer.setText(result.value);}
                        else {invalidate();show(message(result.code));}
                        updateControls();
                    });
                });
            }).show();
    }
    private void invalidate(){
        epoch++;pendingPromptPreview=false;client.setEnabled(false,false);ready=false;verifiedAccount=null;
        selectedModel=null;models=Collections.emptyList();updateModels();updateControls();
    }
    private void show(String text){status.setText(text);}
    private void updateControls(){
        if(closed)return;
        connect.setText(vault.hasKey()?"Проверить подключение":"Подключить бесплатно");
        connect.setEnabled(!busy&&!ready);refresh.setEnabled(!busy&&vault.hasKey());
        reconnect.setEnabled(!busy);save.setEnabled(!busy);delete.setEnabled(!busy&&vault.hasKey());key.setEnabled(!busy);
        disconnect.setEnabled(!busy&&hasSetupConsent());selector.setEnabled(!busy&&ready);
        send.setEnabled(canSend());cancel.setEnabled(busy);
    }
    private void runTask(String label,Runnable work){
        if(busy||closed)return;busy=true;updateControls();show(label);
        worker.execute(()->{
            try{work.run();}catch(RuntimeException e){runOnUiThread(()->{if(!closed){invalidate();show("Операция остановлена.");}});}
            finally{runOnUiThread(()->{if(!closed){busy=false;updateControls();
                if(pendingPromptPreview){pendingPromptPreview=false;if(canSend())confirmPrompt();}
                else if(autoCheck&&foreground&&hasSetupConsent()){autoCheck=false;verifySetup(false);}
            }});}
        });
    }
    private static String message(OpenRouterClient.Code code) {
        switch(code){
            case OK:return "Ответ получен; API подтвердил стоимость 0 и не-BYOK.";
            case OFFLINE:return "Облако отключено.";
            case NO_CONSENT:return "Нет разрешения. Подтвердите подключение.";
            case CANCELLED:return "Отменено.";
            case BUSY:return "Предыдущая операция ещё выполняется.";
            case NO_KEY:return "Ключ недоступен. Подключите аккаунт через браузер.";
            case CATALOG_STALE:return "Каталог устарел. Нажмите «Проверить заново».";
            case MODEL_NOT_ALLOWED:return "Модель не разрешена.";
            case INVALID_REQUEST:return "Проверьте длину запроса.";
            case FREE_ACCOUNT_UNVERIFIED:return "OpenRouter не подтвердил бесплатный аккаунт без BYOK. Проверьте аккаунт и отсутствие сторонних ключей.";
            case QUOTA_EMPTY:return "Бесплатная квота исчерпана. Дождитесь сброса.";
            case QUOTA_UNKNOWN:return "OpenRouter не вернул подтверждённую бесплатную квоту. Платный запрос запрещён.";
            case LIMIT:return "Ограничение частоты проверок. Подождите минуту.";
            case BILLING_BLOCKED:
            case BILLING_UNVERIFIED:return "Облако заблокировано: стоимость или статус биллинга не подтверждены. Проверьте аккаунт OpenRouter; автоматически блокировка не снимается.";
            case RATE_LIMITED:return "Лимит OpenRouter. Подождите; автоповтора нет.";
            case REDIRECT_DENIED:return "Переадресация запрещена.";
            case NETWORK_ERROR:return "Сеть недоступна или ответ не проверен. Проверьте интернет/VPN.";
            case HTTP_ERROR:return "OpenRouter не принял запрос. Проверьте сайт/аккаунт или переподключите ключ.";
            case POLICY_DENIED:return "Запрос не разрешён политикой безопасности.";
            default:return "Ответ сервера не принят. Повтор автоматически не выполняется.";
        }
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("pendingSetupConsent",pendingOAuthConsent);super.onSaveInstanceState(out);}
    @Override protected void onResume(){
        super.onResume();foreground=true;
        if(autoCheck&&!busy&&hasSetupConsent()){autoCheck=false;verifySetup(false);}
        else updateControls();
    }
    @Override protected void onStop(){
        foreground=false;invalidate();autoCheck=hasSetupConsent();key.setText("");
        super.onStop();
    }
    @Override protected void onDestroy(){
        closed=true;foreground=false;client.setEnabled(false,false);worker.shutdownNow();super.onDestroy();
    }
}
