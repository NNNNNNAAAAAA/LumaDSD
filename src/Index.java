package net.lumadsd.tv;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

final class Index extends SQLiteOpenHelper {
    static final String OFF="offline",FAV="@fav",REC="@recent",QUEUE="@queue";
    private final SharedPreferences prefs;
    Index(Context c){
        super(c,"tracks.db",null,4);setWriteAheadLoggingEnabled(true);
        prefs=c.getSharedPreferences("library",Context.MODE_PRIVATE);
    }
    public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE music(k TEXT PRIMARY KEY,lib TEXT,path TEXT,start INTEGER,stop INTEGER,cue INTEGER,title TEXT,artist TEXT,album TEXT,genre TEXT,art TEXT,lrc TEXT,scan INTEGER DEFAULT 0)");
        db.execSQL("ALTER TABLE music ADD COLUMN fingerprint TEXT");
        db.execSQL("CREATE INDEX library ON music(lib)");
        db.execSQL("CREATE INDEX refs ON music(lib,path,cue)");
        db.execSQL("CREATE TABLE lists(name TEXT,k TEXT,PRIMARY KEY(name,k))");
        createArtists(db);
        createDiscovery(db);
    }
    public void onUpgrade(SQLiteDatabase d,int old,int now){
        if(old<2){
            d.execSQL("ALTER TABLE music ADD COLUMN fingerprint TEXT");
            d.execSQL("CREATE INDEX refs ON music(lib,path,cue)");
        }
        if(old<3)createArtists(d);
        if(old<4)createDiscovery(d);
    }
    private void createDiscovery(SQLiteDatabase d){
        for(String field:new String[]{"channels","hz","bits"})
            d.execSQL("ALTER TABLE music ADD COLUMN "+field+" INTEGER DEFAULT 0");
        d.execSQL("CREATE TABLE listening(k TEXT PRIMARY KEY,score INTEGER NOT NULL)");
        d.execSQL("CREATE TABLE excluded_artists(k TEXT PRIMARY KEY,name TEXT NOT NULL)");
        d.execSQL("CREATE TABLE genre_choices(k TEXT PRIMARY KEY,genre TEXT NOT NULL)");
    }
    // Keep corrections separate from tag data. A rescan replaces music rows, not user choices.
    Map<String,String> genreChoices(){
        Map<String,String> choices=new HashMap<>();
        try(Cursor c=db().rawQuery("SELECT k,genre FROM genre_choices",null)){
            while(c.moveToNext())choices.put(c.getString(0),c.getString(1));
        }
        return choices;
    }
    void chooseGenre(List<Song> songs,String genre){
        SQLiteDatabase d=db();d.beginTransaction();
        try{
            for(Song s:songs){
                if(genre.isEmpty())d.delete("genre_choices","k=?",new String[]{s.key()});
                else d.execSQL("INSERT OR REPLACE INTO genre_choices(k,genre) SELECT k,? FROM music WHERE k=?",new Object[]{genre,s.key()});
            }
            d.setTransactionSuccessful();
        }finally{d.endTransaction();}
    }
    void removeOrphans(){
        for(String table:new String[]{"listening","genre_choices"})
            db().delete(table,"NOT EXISTS (SELECT 1 FROM music WHERE music.k="+table+".k)",null);
    }
    // Keys only. Bound the history and give recent choices precedence over old ones.
    void feedback(String key,boolean complete){
        SQLiteDatabase d=db();
        d.beginTransaction();
        try{
            d.execSQL("INSERT OR REPLACE INTO listening(k,score) SELECT ?,"
                +(complete?"min(3,max(0,ifnull(score,0))+1)":"max(-3,min(0,ifnull(score,0))-1)")
                +" FROM (SELECT (SELECT score FROM listening WHERE k=?) AS score)",new Object[]{key,key});
            d.execSQL("DELETE FROM listening WHERE rowid IN (SELECT rowid FROM listening ORDER BY rowid DESC LIMIT -1 OFFSET 512)");
            d.setTransactionSuccessful();
        }finally{d.endTransaction();}
    }
    Map<String,Integer> feedback(){
        Map<String,Integer> result=new LinkedHashMap<>();
        try(Cursor c=db().rawQuery("SELECT k,score FROM listening ORDER BY rowid DESC",null)){
            while(c.moveToNext())result.put(c.getString(0),c.getInt(1));
        }
        return result;
    }
    void clearFeedback(){db().delete("listening",null,null);}
    String[] recent(){return words("SELECT k FROM lists WHERE name=? ORDER BY rowid DESC LIMIT 100",REC);}
    private void createArtists(SQLiteDatabase d){
        d.execSQL("CREATE TABLE artists(k TEXT PRIMARY KEY,name TEXT NOT NULL)");
    }
    Map<String,String> artists(){
        return artistNames(false);
    }
    Map<String,String> excludedArtists(){
        return artistNames(true);
    }
    private Map<String,String> artistNames(boolean excluded){
        Map<String,String> saved=new LinkedHashMap<>();
        String table=excluded?"excluded_artists":"artists";
        try(Cursor c=db().rawQuery("SELECT k,name FROM "+table+" ORDER BY rowid DESC",null)){
            while(c.moveToNext())saved.put(c.getString(0),c.getString(1));
        }
        return saved;
    }
    void artist(String key,String name,boolean save){
        setArtist("artists",key,name,save);
    }
    void exclude(String key,String name,boolean save){
        setArtist("excluded_artists",key,name,save);
    }
    private void setArtist(String table,String key,String name,boolean save){
        if(key.isEmpty()||name.trim().isEmpty())return;
        if(save)db().execSQL("INSERT OR REPLACE INTO "+table+" VALUES(?,?)",new Object[]{key,name});
        else db().delete(table,"k=?",new String[]{key});
    }
    SQLiteDatabase db(){return getWritableDatabase();}
    boolean unchanged(Song s,long stamp,String fingerprint,String compatible){
        if(fingerprint==null)return false;
        ContentValues v=new ContentValues();
        v.put("scan",stamp);v.put("lrc",s.lrc);v.put("art",s.art);
        return db().update("music",v,"k=? AND fingerprint IN (?,?)",new String[]{s.key(),fingerprint,compatible})>0;
    }
    void put(Song s,long stamp){put(s,stamp,null);}
    void put(Song s,long stamp,String fingerprint){
        ContentValues v=new ContentValues();
        v.put("k",s.key());v.put("lib",s.id);v.put("path",s.path);v.put("start",s.from);v.put("stop",s.to);
        v.put("cue",s.cue);putTags(v,s);
        v.put("genre",s.genre);v.put("art",s.art);v.put("lrc",s.lrc);
        if(s.channels>0)v.put("channels",s.channels);
        if(s.sampleRate>0)v.put("hz",s.sampleRate);
        if(s.bitDepth>0)v.put("bits",s.bitDepth);
        if(stamp>0)v.put("scan",stamp);
        if(fingerprint!=null)v.put("fingerprint",fingerprint);
        SQLiteDatabase d=db();
        if(stamp==0){
            if(d.insertWithOnConflict("music",null,v,SQLiteDatabase.CONFLICT_IGNORE)<0){
                v.remove("title");v.remove("artist");v.remove("album");v.remove("genre");
                if(!s.title.equals(Song.stem(s.file())))v.put("title",s.rawTag(0));
                if(!s.artist.isEmpty())v.put("artist",s.rawTag(1));
                if(!s.album.isEmpty())v.put("album",s.rawTag(2));
                if(!s.genre.isEmpty())v.put("genre",s.genre);
                d.update("music",v,"k=?",new String[]{s.key()});
            }
        }else{
            if(s.cue){
                // Automatic scans may reuse a folder cover and never open the audio file.
                if(s.channels==0&&s.genre.isEmpty())v.remove("genre");
                if(d.update("music",v,"k=?",new String[]{s.key()})>0)return;
                v.put("genre",s.genre);
            }
            d.replaceOrThrow("music",null,v);
        }
    }
    private static void putTags(ContentValues v,Song s){
        v.put("title",s.rawTag(0));v.put("artist",s.rawTag(1));v.put("album",s.rawTag(2));
    }
    void updateTags(Song s){
        ContentValues v=new ContentValues();putTags(v,s);
        db().update("music",v,"k=?",new String[]{s.key()});
    }
    Song read(Cursor c){
        Song s=new Song(c.getString(1),c.getString(2));s.from=c.getLong(3);s.to=c.getLong(4);s.cue=c.getInt(5)>0;
        s.title=c.getString(6);s.artist=c.getString(7);s.album=c.getString(8);s.genre=c.getString(9);s.art=c.getString(10);s.lrc=c.getString(11);
        s.channels=c.getInt(c.getColumnIndexOrThrow("channels"));
        s.sampleRate=c.getInt(c.getColumnIndexOrThrow("hz"));
        s.bitDepth=c.getInt(c.getColumnIndexOrThrow("bits"));
        if(s.cue)s.artist=Song.cueArtist(s.artist);
        if(s.mp3()){
            for(int i=0;i<3;i++)s.setTag(i,s.rawTag(i));
            if(s.repaired()&&prefs.getBoolean(s.tagKey(),false))s.original(true);
        }
        return s;
    }
    ArrayList<Song> query(String where,String... args){
        ArrayList<Song> songs=new ArrayList<>();
        String table=where.startsWith("JOIN")?"music":VISIBLE;
        try(Cursor c=db().rawQuery("SELECT m.* FROM "+table+" m "+where,args)){
            while(c.moveToNext())songs.add(read(c));
        }
        return songs;
    }
    String[] words(String sql,String... args){
        ArrayList<String> names=new ArrayList<>();
        try(Cursor c=db().rawQuery(sql,args)){while(c.moveToNext())names.add(c.getString(0));}
        return names.toArray(new String[0]);
    }
    Set<String> favoriteKeys(){
        return new HashSet<>(Arrays.asList(words("SELECT k FROM lists WHERE name=?",FAV)));
    }
    void add(String list,Song s){
        put(s,0);link(list,s);
    }
    void link(String list,Song s){
        db().execSQL("INSERT OR REPLACE INTO lists VALUES(?,?)",new Object[]{list,s.key()});
    }
    boolean has(String name,Song s){
        return DatabaseUtils.longForQuery(db(),"SELECT count(*) FROM lists WHERE name=? AND k=?",new String[]{name,s.key()})>0;
    }
    void unlink(String name,Song s){db().delete("lists","name=? AND k=?",new String[]{name,s.key()});}
    ArrayList<Song> list(String name){
        return query("JOIN lists l ON m.k=l.k WHERE l.name=? ORDER BY l.rowid"+(name.equals(REC)?" DESC LIMIT 100":""),name);
    }
    void queue(List<Song> songs){
        SQLiteDatabase d=db();d.beginTransaction();
        try{
            d.delete("lists","name=?",new String[]{QUEUE});
            for(Song s:songs){
                if(DatabaseUtils.longForQuery(d,"SELECT count(*) FROM music WHERE k=?",new String[]{s.key()})==0)put(s,0);
                link(QUEUE,s);
            }
            d.setTransactionSuccessful();
        }finally{d.endTransaction();}
    }
    void remove(String id){
        db().delete("listening","k IN (SELECT k FROM music WHERE lib=?)",new String[]{id});
        db().delete("genre_choices","k IN (SELECT k FROM music WHERE lib=?)",new String[]{id});
        db().delete("lists","k IN (SELECT k FROM music WHERE lib=?)",new String[]{id});
        db().delete("music","lib=?",new String[]{id});
    }
    static final String ORDER=" ORDER BY album COLLATE NOCASE,path COLLATE NOCASE,start";
    // Keep an explicitly queued whole album playable, but avoid duplicating its CUE tracks in the index.
    static final String VISIBLE="(SELECT * FROM music a WHERE scan>=0 AND (cue=1 OR NOT EXISTS "+
        "(SELECT 1 FROM music b WHERE b.lib=a.lib AND b.path=a.path AND b.cue=1 AND b.scan>=0)))";
}
