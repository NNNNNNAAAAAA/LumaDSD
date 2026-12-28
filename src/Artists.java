package net.lumadsd.tv;

import java.util.*;
import java.util.regex.Pattern;

/** Device-local artist identities, independent of sources and individual song favorites. */
final class Artists {
    private static final Pattern SEPARATOR=Pattern.compile(
        "(?i)\\s*(?:[;；、]|(?<=\\s)[/&]|[/&](?=\\s)|(?<=\\p{IsHan})[/&,]|[/&,](?=\\p{IsHan})|\\s+(?:feat\\.?|ft\\.?)\\s+)\\s*");
    private static final Pattern KANA=Pattern.compile("[ぁ-ヿｦ-ﾟ]");
    final Map<String,String> names=new LinkedHashMap<>();
    final Map<String,ArrayList<Song>> groups=new HashMap<>();
    final Map<String,String[]> identities=new HashMap<>();
    final Map<String,String> saved;
    Artists(List<Song> tracks,Map<String,String> saved){
        this.saved=saved;
        Map<String,Map<String,String>> cache=new HashMap<>();
        for(Song song:tracks){
            Map<String,String> credits=cache.computeIfAbsent(song.artist,raw->{
                Map<String,String> parts=credits(raw);
                identities.put(raw,parts.keySet().toArray(new String[0]));
                return parts;
            });
            if(credits.isEmpty())groups.computeIfAbsent("",k->new ArrayList<>()).add(song);
            for(Map.Entry<String,String> entry:credits.entrySet()){
                names.putIfAbsent(entry.getKey(),entry.getValue());
                groups.computeIfAbsent(entry.getKey(),k->new ArrayList<>()).add(song);
            }
        }
        if(groups.containsKey(""))names.put("","未标注");
    }
    static Map<String,String> credits(String raw){
        Map<String,String> names=new LinkedHashMap<>();
        for(String part:SEPARATOR.split(LyricMatch.normalize(raw))){
            String name=part.trim();
            if(name.isEmpty()||name.equalsIgnoreCase("unknown artist")||name.equals("未知艺术家")||name.equals("未标注"))continue;
            String key=Initials.fold(KANA.matcher(name).find()?name:LyricSources.simplify(name));
            names.putIfAbsent(key,name);
        }
        return names;
    }
}
