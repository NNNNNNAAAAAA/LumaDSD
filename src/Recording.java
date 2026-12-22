package net.lumadsd.tv;

import java.text.Normalizer;
import java.util.*;

/** Conservative matching for library copies. Never strip version or language markers. */
final class Recording {
    static String key(String s){
        return Normalizer.normalize(s==null?"":s,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replace("&amp;","&").replaceAll("[\\s\\p{Z}]+","");
    }
    static String artists(String s){
        String[] parts=key(s).split("[/、&;]+");
        Arrays.sort(parts);return String.join("/",parts);
    }
    static boolean time(long expected,long actual){
        return expected>30000&&actual>30000&&Math.abs(expected-actual)<=2000;
    }
    static boolean matches(Song s,String title,String artist,String album,long expected){
        if(expected<=30000||key(title).isEmpty()||artists(artist).isEmpty()||key(album).isEmpty())return false;
        if(!key(title).equals(key(s.title))||!artists(artist).equals(artists(s.artist))||
                !key(album).equals(key(s.album)))return false;
        if(s.path.startsWith("/")||s.path.contains("\\")||Arrays.asList(s.path.split("/")).contains(".."))return false;
        if(s.to>0&&!time(expected,s.to-s.from))return false;
        return s.path.toLowerCase(Locale.ROOT).matches("(?s).+\\.(flac|ape|wav|tak|aif|aiff|alac|m4a|dsf|dsd|dff|tta)");
    }
    static boolean lossless(String codec){
        return codec.startsWith("pcm_")||codec.startsWith("dsd")||
            Arrays.asList("dst","flac","ape","alac","tak","tta").contains(codec);
    }
}
