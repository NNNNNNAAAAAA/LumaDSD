package net.lumadsd.tv;

import java.nio.charset.*;
import java.util.Arrays;

/** Recover legacy MP3 text only when byte-for-byte reversible and strongly supported. */
final class TagText {
    private static final Charset GB=Charset.forName("GB18030");
    static String repair(String value,String path){
        if(value==null||value.length()<2||value.length()>2048)return value;
        boolean control=false;
        int high=0,run=0,longest=0;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(c>255)return value;
            if(c>=128){
                high++;
                if(c<160)control=true;
                longest=Math.max(longest,++run);
            }else run=0;
        }
        if(high<2)return value;
        byte[] raw=value.getBytes(StandardCharsets.ISO_8859_1);
        for(Charset charset:new Charset[]{StandardCharsets.UTF_8,GB}){
            String fixed=new String(raw,charset);
            if(fixed.indexOf('\ufffd')>=0||!Arrays.equals(raw,fixed.getBytes(charset)))continue;
            int eastAsian=0,kana=0;
            for(int i=0;i<fixed.length();i++){
                char c=fixed.charAt(i);
                if(c>='\u3041'&&c<='\u30fa'){kana++;eastAsian++;}
                else if(c>='\u4e00'&&c<='\u9fff')eastAsian++;
            }
            if(eastAsian==0)continue;
            if(path.contains(fixed)||eastAsian>=2&&(control||kana>=2||longest>=6))return fixed;
        }
        return value;
    }
}
