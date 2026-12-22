package net.lumadsd.tv;

import java.util.*;

/** In-memory, per installed source revision. Elapsed time, never the device wall clock. */
final class SourceHealth {
    static final List<String> PLATFORMS=Arrays.asList("tx","wy","kw","kg");
    static String label(String key){
        switch(key){
            case "tx":return "QQ音乐";
            case "wy":return "网易云";
            case "kw":return "酷我";
            case "kg":return "酷狗";
            default:return "";
        }
    }
    private static final class State { int failures;long until; }
    private final Map<String,State> records=new LinkedHashMap<>();
    synchronized List<String> paused(String revision,long now){
        List<String> skip=new ArrayList<>();
        for(String platform:PLATFORMS){
            State state=records.get(revision+"."+platform);
            if(state!=null&&now<state.until)skip.add(platform);
        }
        return skip;
    }
    synchronized void result(String revision,String platform,String outcome,long now){
        if(!PLATFORMS.contains(platform))return;
        String key=revision+"."+platform;
        if("ok".equals(outcome)||"miss".equals(outcome)){records.remove(key);return;}
        // A missing recording or account-specific refusal isn't a platform outage.
        if(!"offline".equals(outcome)&&!"limited".equals(outcome))return;
        if(records.size()>=128&&!records.containsKey(key))records.remove(records.keySet().iterator().next());
        State state=records.computeIfAbsent(key,k->new State());
        if("limited".equals(outcome))state.until=now+600000;
        else if(++state.failures>=2)state.until=Math.max(state.until,now+120000);
    }
}
