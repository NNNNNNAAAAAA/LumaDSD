package net.lumadsd.tv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Password-protected source file. Authenticate the whole file before interpreting any of it. */
final class SourceEnvelope {
    private static final String MAGIC="LUMA-ENC/", HEADER=MAGIC+"1:";
    private static final int SALT=16, NONCE=12, TAG=16, KEY=32, ROUNDS=600000;
    static final int LIMIT=320*1024;
    static int wireLimit(int max){
        return HEADER.length()+4*((max+SALT+NONCE+TAG+2)/3)+5; // optional BOM and CRLF
    }
    static String decode(byte[] bytes,int max)throws IOException{
        String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if(bytes.length>max&&(bytes.length>wireLimit(max)||!locked(s)))throw new IOException();
        return s;
    }
    private static String strip(String s){
        return (s.startsWith("\ufeff")?s.substring(1):s).trim();
    }
    static boolean locked(String wire){return strip(wire).startsWith(MAGIC);}
    static final class Problem extends IOException {
        Problem(String message){super(message);}
    }
    private final byte[] box,salt;
    SourceEnvelope(String wire)throws IOException{
        String text=strip(wire);
        if(!text.startsWith(HEADER))throw new Problem("加密格式不支持，请先更新 Luma");
        if(text.length()>wireLimit(LIMIT))throw new Problem("加密音源超过大小限制");
        String encoded=text.substring(HEADER.length());
        try{box=Base64.getDecoder().decode(encoded);}
        catch(IllegalArgumentException e){throw new Problem("加密音源格式不完整");}
        int size=box.length-SALT-NONCE-TAG;
        if(size<1||size>LIMIT)throw new Problem("加密音源大小异常");
        if(!Base64.getEncoder().encodeToString(box).equals(encoded))throw new Problem("加密音源格式不完整");
        salt=Arrays.copyOf(box,SALT);
    }
    static final class Opened {
        final String text;
        // Only persist this file-specific key after wrapping it with AndroidKeyStore.
        final String key;
        Opened(String text,String key){this.text=text;this.key=key;}
    }
    Opened unlock(char[] password)throws IOException,GeneralSecurityException{
        PBEKeySpec spec=new PBEKeySpec(password,salt,ROUNDS,KEY*8);
        try{
            byte[] key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            try{
                String plain=open(key);
                return new Opened(plain,Base64.getEncoder().encodeToString(key));
            }finally{Arrays.fill(key,(byte)0);}
        }finally{spec.clearPassword();}
    }
    String reopen(String saved)throws IOException,GeneralSecurityException{
        byte[] key=Base64.getDecoder().decode(saved);
        try{
            if(key.length!=KEY)throw new IOException();
            return open(key);
        }finally{Arrays.fill(key,(byte)0);}
    }
    private String open(byte[] key)throws IOException,GeneralSecurityException{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(TAG*8,box,SALT,NONCE));
        cipher.updateAAD(HEADER.getBytes(StandardCharsets.US_ASCII));
        cipher.updateAAD(salt);
        byte[] data;
        try{data=cipher.doFinal(box,SALT+NONCE,box.length-SALT-NONCE);}
        catch(BadPaddingException bad){throw new Problem("密码不正确或文件已损坏");}
        try{
            String plain=decode(data,LIMIT);
            if(locked(plain)||plain.indexOf('\0')>=0||strip(plain).isEmpty()||strip(plain).startsWith("<"))
                throw new IOException();
            return plain;
        }finally{Arrays.fill(data,(byte)0);}
    }
}
