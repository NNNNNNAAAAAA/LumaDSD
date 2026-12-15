package net.lumadsd.tv;

import java.text.Normalizer;
import java.util.*;

/** One cache per library snapshot. Build on the scanner thread before publishing to the UI. */
final class Initials {
    static final String ABC="abcdefghijklmnopqrstuvwxyz#";
    private final Map<String,Key> keys=new HashMap<>();
    private final Map<String,String> paths=new HashMap<>();
    Key get(String value){return keys.computeIfAbsent(value,Key::new);}
    String path(Song s){return paths.computeIfAbsent(s.path,Initials::fold);}
    void prepare(Song s){
        get(s.title);get(s.artist);get(s.album);path(s);
    }
    boolean matches(Song s,Query q){
        // A single A, F, L or C should not return the entire FLAC library.
        return get(s.title).matches(q)||get(s.artist).matches(q)||get(s.album).matches(q)||
            (!q.singleLetter&&path(s).contains(q.raw));
    }
    static String fold(String value){
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
    static String normalize(String value){
        String decomposed=Normalizer.normalize(value,Normalizer.Form.NFD);
        StringBuilder out=new StringBuilder();
        for(int i=0;i<decomposed.length();i++){
            char c=decomposed.charAt(i);
            if(Character.getType(c)!=Character.NON_SPACING_MARK)out.append(c);
        }
        return out.toString();
    }
    static final class Query {
        final String raw,compact;
        final boolean singleLetter;
        Query(String value){
            raw=fold(value);
            singleLetter=raw.length()==1&&raw.charAt(0)>='a'&&raw.charAt(0)<='z';
            compact=normalize(raw).replaceAll("[^\\p{L}\\p{N}]","");
        }
    }
    static String reading(String text,int i){
        char c=text.charAt(i),next=i+1<text.length()?text.charAt(i+1):0;
        if(c=='乐'||c=='樂'){
            if((i>0&&"音声聲器弦交民古配奏".indexOf(text.charAt(i-1))>=0)
                    ||"队隊团團章谱譜曲器手坛壇".indexOf(next)>=0)return "yue";
        }
        if(c=='重'&&"庆慶逢来來新生温溫复複叠疊".indexOf(next)>=0)return "chong";
        if((c=='长'||c=='長')&&"大成".indexOf(next)>=0)return "zhang";
        if((c=='单'||c=='單')&&(text.startsWith("依纯",i+1)||text.startsWith("依純",i+1)))return "shan";
        return Han.read(c);
    }
    static final class Key {
        final String raw,initials,full,sort;
        final int section;
        Key(String value){
            raw=fold(value);
            String text=normalize(raw);
            StringBuilder first=new StringBuilder(),words=new StringBuilder();
            boolean latin=false;
            for(int i=0;i<text.length();i++){
                char c=text.charAt(i);
                String word=reading(text,i);
                if(!word.isEmpty()){
                    words.append(word);first.append(word.charAt(0));latin=false;
                }else if(Character.isLetterOrDigit(c)){
                    boolean letter=c>='a'&&c<='z';
                    if(!letter||!latin)first.append(c);
                    words.append(c);latin=letter;
                }else latin=false;
            }
            full=words.toString();initials=first.toString();
            int pos=full.isEmpty()?-1:ABC.indexOf(full.charAt(0));
            section=pos<0?26:pos;
            sort=section==26?"{"+full:full;
        }
        boolean matches(Query q){
            if(q.singleLetter)return full.startsWith(q.raw);
            return raw.contains(q.raw)||(!q.compact.isEmpty()&&(initials.contains(q.compact)||
                (q.compact.length()>1&&full.contains(q.compact))));
        }
    }
}
