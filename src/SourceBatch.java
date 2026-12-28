package net.lumadsd.tv;

import java.util.*;
import org.json.JSONObject;

/** One interactive import. It holds no password and never executes a script. */
final class SourceBatch {
    final List<Item> items=new ArrayList<>();
    final SourceLinks links;
    volatile boolean cancelled;
    SourceBatch(SourceLinks links){
        this.links=links;
        for(SourceLinks.Link link:links.items)items.add(new Item(link,items.size()+1));
    }
    static final class Item {
        final SourceLinks.Link link;
        final int index;
        String raw,wrapped;
        SourceEnvelope locked;
        String title="",status="";
        boolean retry,added;
        Item(SourceLinks.Link link,int index){this.link=link;this.index=index;}
        String label(){
            return index+" · "+link.provider+(title.isEmpty()?"":" · "+title);
        }
        void finish(String message,boolean failed){
            status=message;retry=failed;
            raw=null;wrapped=null;locked=null;
        }
        void fetch(Online.LinkReader download){
            try{
                String wire=download.get(link.address);
                if(SourceEnvelope.locked(wire))locked=new SourceEnvelope(wire);
                else parse(wire,null);
            }catch(SourceDownload.ShareProblem|SourceEnvelope.Problem e){finish(e.getMessage(),true);}
            catch(Exception e){finish("获取失败，请检查链接或网络",true);}
        }
        void parse(String text,String key){
            try{
                JSONObject info=SourceFormat.parse(text);
                String version=SourceFeed.version(text);
                title=SourceFormat.label(info.optString("name"))+(version.isEmpty()?"":" · "+version);
                if(!info.has("script"))title+=" · 歌单";
                raw=text;wrapped=key;locked=null;
            }catch(Exception|StackOverflowError e){finish("无法识别文件格式",true);}
        }
        void unlock(char[] password)throws Exception{
            SourceEnvelope.Opened opened=locked.unlock(password);
            parse(opened.text,Library.crypt(opened.key,true));
        }
    }
    Item nextLocked(){
        for(Item item:items)if(item.locked!=null)return item;
        return null;
    }
    void unlock(Item first,char[] password)throws Exception{
        first.unlock(password);
        for(Item item:items){
            if(cancelled||Thread.currentThread().isInterrupted())break;
            if(item.locked==null)continue;
            try{item.unlock(password);}
            catch(Exception otherPassword){/* Ask separately for other passwords. */}
        }
    }
    List<Item> choices(Set<String> installed){
        List<Item> ready=new ArrayList<>();
        Map<String,Integer> seen=new HashMap<>();
        for(Item item:items){
            if(item.raw==null)continue;
            String digest=SourceFeed.digest(item.raw);
            if(installed.contains(digest)){item.finish("已订阅相同内容",false);continue;}
            Integer duplicate=seen.putIfAbsent(digest,item.index);
            if(duplicate!=null){item.finish("与第 "+duplicate+" 项内容相同",false);continue;}
            ready.add(item);
        }
        return ready;
    }
    String report(){
        StringBuilder text=new StringBuilder();
        if(links.duplicates>0)text.append("重复链接已合并 ").append(links.duplicates).append(" 条\n");
        if(links.invalid>0)text.append("已忽略无效或无关链接 ").append(links.invalid).append(" 条\n");
        for(Item item:items)text.append(item.label()).append("\n").append(item.status).append("\n\n");
        return text.toString().trim();
    }
}
