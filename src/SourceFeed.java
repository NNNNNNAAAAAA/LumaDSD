package net.lumadsd.tv;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.*;

/** Compare the downloaded text without loading or running any plugin code. */
final class SourceFeed {
    private static final Pattern HEADER=Pattern.compile("(?im)^[ \\t]*(?:(?:/\\*+|\\*|//)[ \\t]*)?@version[ \\t]+v?([0-9][0-9A-Za-z._+-]{0,39})(?=\\s|$)");
    private static final Pattern FIELD=Pattern.compile("(?:^|[,{\\s])['\"]?version['\"]?\\s*:\\s*['\"]v?([0-9][0-9A-Za-z._+-]{0,39})['\"]");
    static final long DAY=86400000L;
    static boolean due(long now,long last){
        return last<=0||last>now||now-last>=DAY;
    }
    static String version(String raw){
        Matcher header=HEADER.matcher(raw);
        if(header.find())return header.group(1);
        Matcher field=FIELD.matcher(raw);
        return field.find()?field.group(1):"";
    }
    static boolean older(String from,String to){
        String numeric="[0-9]{1,6}(?:\\.[0-9]{1,6}){1,3}";
        if(!from.matches(numeric)||!to.matches(numeric))return false;
        String[] x=from.split("\\."),y=to.split("\\.");
        for(int i=0;i<Math.max(x.length,y.length);i++){
            int a=i<x.length?Integer.parseInt(x[i]):0,b=i<y.length?Integer.parseInt(y[i]):0;
            if(a!=b)return a>b;
        }
        return false;
    }
    static String digest(String raw){
        String text=raw.replaceFirst("^\\ufeff","").replace("\r\n","\n").trim();
        try{
            byte[] sum=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte b:sum)result.append(Integer.toHexString((b&255)+256).substring(1));
            return result.toString();
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
}
