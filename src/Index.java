package net.lumadsd.tv;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

final class Index extends SQLiteOpenHelper {
    static final String OFF="offline",FAV="@fav",REC="@recent",QUEUE="@queue";
    private final SharedPreferences prefs;
    Index(Context c){
        super(c,"tracks.db",null,3);setWriteAheadLoggingEnabled(true);
        prefs=c.getSharedPreferences("library",Context.MODE_PRIVATE);
    }
    public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE music(k TEXT PRIMARY KEY,lib TEXT,path TEXT,start INTEGER,stop INTEGER,cue INTEGER,title TEXT,artist TEXT,album TEXT,genre TEXT,art TEXT,lrc TEXT,scan INTEGER DEFAULT 0)");
        db.execSQL("ALTER TABLE music ADD COLUMN fingerprint TEXT");
        db.execSQL("CREATE INDEX library ON music(lib)");
        db.execSQL("CREATE INDEX refs ON music(lib,path,cue)");
        db.execSQL("CREATE TABLE lists(name TEXT,k TEXT,PRIMARY KEY(name,k))");
        createArtists(db);
    }
    public void onUpgrade(SQLiteDatabase d,int old,int now){
        if(old<2){
            d.execSQL("ALTER TABLE music ADD COLUMN fingerprint TEXT");
            d.execSQL("CREATE INDEX refs ON music(lib,path,cue)");
        }
        if(old<3)createArtists(d);
    }
    private void createArtists(SQLiteDatabase d){
        d.execSQL("CREATE TABLE artists(k TEXT PRIMARY KEY,name TEXT NOT NULL)");
    }
    Map<String,String> artists(){
        Map<String,String> saved=new LinkedHashMap<>();
        try(Cursor c=db().rawQuery("SELECT k,name FROM artists ORDER BY rowid DESC",null)){
            while(c.moveToNext())saved.put(c.getString(0),c.getString(1));
        }
        return saved;
    }
    void artist(String key,String name,boolean save){
        if(key.isEmpty()||name.trim().isEmpty())return;
        if(save)db().execSQL("INSERT OR REPLACE INTO artists VALUES(?,?)",new Object[]{key,name});
        else db().delete("artists","k=?",new String[]{key});
    }
    SQLiteDatabase db(){return getWritableDatabase();}
    boolean unchanged(Song s,long stamp,String fingerprint){
        if(fingerprint==null)return false;
        ContentValues v=new ContentValues();
        v.put("scan",stamp);v.put("lrc",s.lrc);v.put("art",s.art);
        return db().update("music",v,"k=? AND fingerprint=?",new String[]{s.key(),fingerprint})>0;
    }
    void put(Song s,long stamp){put(s,stamp,null);}
    void put(Song s,long stamp,String fingerprint){
        ContentValues v=new ContentValues();
        v.put("k",s.key());v.put("lib",s.id);v.put("path",s.path);v.put("start",s.from);v.put("stop",s.to);
        v.put("cue",s.cue);putTags(v,s);
        v.put("genre",s.genre);v.put("art",s.art);v.put("lrc",s.lrc);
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
        }else d.replaceOrThrow("music",null,v);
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
        db().delete("lists","k IN (SELECT k FROM music WHERE lib=?)",new String[]{id});
        db().delete("music","lib=?",new String[]{id});
    }
    static final String ORDER=" ORDER BY album COLLATE NOCASE,path COLLATE NOCASE,start";
    // Keep an explicitly queued whole album playable, but avoid duplicating its CUE tracks in the index.
    static final String VISIBLE="(SELECT * FROM music a WHERE scan>=0 AND (cue=1 OR NOT EXISTS "+
        "(SELECT 1 FROM music b WHERE b.lib=a.lib AND b.path=a.path AND b.cue=1 AND b.scan>=0)))";
}
