package com.neurofusion.ai.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypted key storage. Neither key plaintext nor prompt is written to preferences or logs. */
public final class CloudKeyVault {
    private static final String ALIAS="neurofusion_openrouter_aes_v1";
    private static final Object LOCK=new Object();
    private final SharedPreferences prefs;
    public CloudKeyVault(Context context) {
        prefs=context.getApplicationContext().getSharedPreferences("cloud_key_vault",Context.MODE_PRIVATE);
    }
    private KeyStore keyStore() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);return ks;
    }
    private SecretKey key(boolean create) throws Exception {
        KeyStore ks=keyStore();
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        if(!create)throw new IllegalStateException("Key unavailable");
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return kg.generateKey();
    }
    public boolean hasKey(){return prefs.contains("ciphertext") && prefs.contains("iv") && prefs.contains("account");}
    /** Non-secret local identifier, regenerated for each stored credential; never sent to provider. */
    public String accountRef(){return hasKey()?prefs.getString("account",null):null;}
    public void save(String value) throws Exception {
        if(!OpenRouterClient.validApiKey(value))throw new IllegalArgumentException("Invalid key");
        synchronized(LOCK) {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true));
            byte[] plain=value.getBytes(StandardCharsets.UTF_8); byte[] encrypted;
            try{encrypted=c.doFinal(plain);}finally{java.util.Arrays.fill(plain,(byte)0);}
            if(!prefs.edit().putString("ciphertext",Base64.encodeToString(encrypted,Base64.NO_WRAP))
                    .putString("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP))
                    .putString("account",UUID.randomUUID().toString()).commit())
                throw new IllegalStateException("Storage error");
        }
    }
    public static final class Credential {
        public final String key,accountRef;
        private Credential(String key,String accountRef){this.key=key;this.accountRef=accountRef;}
    }
    public Credential read() throws Exception {
        synchronized(LOCK) {
            if(!hasKey())throw new IllegalStateException("Missing key");
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,
                    Base64.decode(prefs.getString("iv",""),Base64.NO_WRAP)));
            byte[] plain=c.doFinal(Base64.decode(prefs.getString("ciphertext",""),Base64.NO_WRAP));
            try {
                String value=new String(plain,StandardCharsets.UTF_8);
                if(!OpenRouterClient.validApiKey(value))throw new IllegalStateException("Invalid stored key");
                return new Credential(value,prefs.getString("account",""));
            }finally{java.util.Arrays.fill(plain,(byte)0);}
        }
    }
    public void delete() throws Exception {
        synchronized(LOCK) {
            keyStore().deleteEntry(ALIAS);
            if(!prefs.edit().clear().commit())throw new IllegalStateException("Storage error");
        }
    }
}
