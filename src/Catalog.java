package net.lumadsd.tv;

import android.content.SharedPreferences;
import org.json.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Main-thread library records. Passwords enter this store only in encrypted form. */
final class Catalog {
    static final class Entry {
        final String id,name,address,user,cipher,root,smbHost;
        String parent="";
        String dir;
        Entry(String id,String name,String address,String user,String cipher,String root,String dir){
            this.id=id==null?UUID.randomUUID().toString():id;
            this.name=name;this.address=address;this.user=user;this.cipher=cipher;this.root=root;
            this.dir=dir.startsWith(root)?dir:root;
            String server=local()||groupOnly()?"":Library.server(Library.normalize(address));
            smbHost=Library.validServer(server)?server.split(":",2)[0].toLowerCase(Locale.ROOT):"";
        }
        Entry(JSONObject o)throws JSONException{
            this(o.getString("id"),o.getString("name"),o.getString("address"),
                o.optString("user"),o.optString("cipher"),o.optString("root"),o.optString("dir"));
            parent=o.optString("parent");
        }
        JSONObject json()throws JSONException{
            return new JSONObject().put("id",id).put("name",name).put("parent",parent).put("address",address)
                .put("user",user).put("cipher",cipher).put("root",root).put("dir",dir);
        }
        boolean local(){return address.equals("local")||address.startsWith("content://");}
        boolean groupOnly(){return address.isEmpty();}
        boolean shortcut(){return !parent.isEmpty();}
        String description(){
            if(groupOnly())return "目录合集";
            if(local())return "本地  /  "+(root.isEmpty()?name:root);
            return "SMB  /  "+address+(root.isEmpty()?"":"/"+root);
        }
        Entry pin(String label,String path){
            if(local())return new Entry(null,label,address,user,cipher,path,path);
            String sub=path.isEmpty()?"":"/"+path.substring(0,path.length()-1);
            return new Entry(null,label,address+sub,user,cipher,"","");
        }
        boolean sameLocation(Entry other){
            return address.equals(other.address)&&user.equals(other.user)&&root.equals(other.root);
        }
        boolean matches(String server,String login){
            return !local()&&Library.server(address).equalsIgnoreCase(Library.server(server))&&user.equals(login);
        }
    }

    final ArrayList<Entry> entries=new ArrayList<>();
    private final SharedPreferences prefs;
    Entry active;

    Catalog(SharedPreferences prefs)throws JSONException{
        this.prefs=prefs;
        if(!prefs.contains("catalog")&&prefs.contains("address")){
            String a=prefs.getString("address","");
            boolean local=a.equals("local")||a.startsWith("content://");
            active=new Entry(null,local?"本地音乐":a,a,prefs.getString("user",""),
                prefs.getString("secret",""),"",prefs.getString("dir",""));
            entries.add(active);
            persist();
        }else{
            JSONArray saved=new JSONArray(prefs.getString("catalog","[]"));
            for(int i=0;i<saved.length();i++){
                Entry entry=new Entry(saved.getJSONObject(i));
                entries.add(entry);
                if(entry.id.equals(prefs.getString("active","")))active=entry;
            }
        }
    }
    // A view over saved locations. Never pool connections, credentials or index keys by host.
    Map<String,List<Entry>> smbFolders(){
        Map<String,List<Entry>> hosts=new LinkedHashMap<>();
        for(Entry entry:entries)if(!entry.smbHost.isEmpty())
            hosts.computeIfAbsent(entry.smbHost,key->new ArrayList<>()).add(entry);
        return hosts;
    }
    void select(Entry selected){
        active=selected;persist();
    }
    Entry owner(Entry item){
        if(item!=null&&item.shortcut()){
            for(Entry e:entries)if(e.id.equals(item.parent))return e;
        }
        return item;
    }
    ArrayList<Entry> folders(Entry group){
        ArrayList<Entry> list=new ArrayList<>();
        for(Entry e:entries)if(e.parent.equals(group.id))list.add(e);
        return list;
    }
    void addFolder(Entry group,Entry item){
        if(!entries.contains(group))entries.add(group);
        item.parent=group.id;
        entries.add(item);
        persist();
    }
    void save(Entry before,Entry after,boolean open){
        if(before==null)entries.add(after);
        else{
            after.parent=before.parent;
            entries.set(entries.indexOf(before),after);
        }
        if(open||(before!=null&&active==before))active=after;
        persist();
    }
    void remove(Entry item){
        entries.removeIf(e->e==item||e.parent.equals(item.id));
        if(!entries.contains(active))active=null;
        persist();
    }
    void remember(String path){
        if(active!=null&&!active.dir.equals(path)&&path.startsWith(active.root)){
            active.dir=path;persist();
        }
    }
    private void persist(){
        JSONArray data=new JSONArray();
        try{for(Entry e:entries)data.put(e.json());}
        catch(JSONException e){throw new IllegalStateException(e);}
        prefs.edit().putString("catalog",data.toString()).putString("active",active==null?"":active.id)
            .remove("address").remove("user").remove("secret").remove("dir").apply();
    }
}
