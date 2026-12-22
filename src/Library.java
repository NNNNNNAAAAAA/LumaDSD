package net.lumadsd.tv;

import android.security.keystore.*;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.io.*;
import jcifs.CIFSContext;
import jcifs.SmbConstants;
import jcifs.dcerpc.DcerpcHandle;
import jcifs.dcerpc.msrpc.MsrpcShareEnum;
import jcifs.smb.*;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.util.concurrent.ConcurrentHashMap;

final class Library {
    final String address,login;
    private final String pass;
    private CIFSContext ctx;
    final File sandbox;
    Library(String address,String user,String pass,File sandbox){
        this.address=normalize(address);
        login=user.trim();this.pass=pass;this.sandbox=sandbox;
    }
    static String normalize(String input){
        String s=input.trim();
        if(s.startsWith("content://"))return s;
        return s.replace('\\','/').replaceFirst("(?i)^smb://","").replaceFirst("^/+","")
            .replaceAll("/{2,}","/").replaceFirst("/+$","");
    }
    static String server(String address){return address.split("/",2)[0];}
    static boolean validServer(String host){
        if(!host.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*(:[0-9]{1,5})?"))return false;
        int colon=host.indexOf(':');
        if(colon<0)return true;
        int port=Integer.parseInt(host.substring(colon+1));
        return port>0&&port<=65535;
    }
    boolean shares(String path){
        return !local()&&path.isEmpty()&&!address.contains("/");
    }
    private void checkAddress()throws IOException{
        if(!validServer(server(address))||address.contains("/../")||address.endsWith("/.."))
            throw new IOException("请填写服务器 IP 或主机名");
    }
    private void listShares(Folder result)throws Exception{
        checkAddress();
        // Keep the original authority, including any non-default SMB port.
        String endpoint="ncacn_np:"+address+"[endpoint=\\PIPE\\srvsvc]";
        MsrpcShareEnum request=new MsrpcShareEnum(address.split(":",2)[0]);
        try(DcerpcHandle handle=DcerpcHandle.getHandle(endpoint,context())){
            handle.sendrecv(request);
            if(request.retval!=0)throw new SmbException(request.retval,true);
            for(FileEntry share:request.getEntries()){
                String name=share.getName();
                if(share.getType()==SmbConstants.TYPE_SHARE && name!=null&&!name.isEmpty()
                    &&!name.endsWith("$")&&!name.contains("/")&&!name.contains("\\")
                    &&!name.equals(".")&&!name.equals(".."))result.items.add(name+"/");
            }
        }
    }
    static String crypt(String s,boolean encrypt) throws Exception {
        if(s.isEmpty())return "";
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        String alias="luma.smb";
        if(!store.containsAlias(alias)){
            KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
            gen.generateKey();
        }
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        java.security.Key key=store.getKey(alias,null);
        if(encrypt){
            c.init(Cipher.ENCRYPT_MODE,key);
            return Base64.encodeToString(c.getIV(),2)+"."+Base64.encodeToString(c.doFinal(s.getBytes(StandardCharsets.UTF_8)),2);
        }
        String[] parts=s.split("\\.");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.decode(parts[0],2)));
        return new String(c.doFinal(Base64.decode(parts[1],2)),StandardCharsets.UTF_8);
    }
    ContentResolver resolver;
    interface Preferred { Pick find(String path,WebAudio.Session session)throws Exception; }
    static final class Pick {
        final Library library;
        final Song track;
        final long expected;
        Pick(Library library,Song track,long expected){
            this.library=library;this.track=track;this.expected=expected;
        }
    }
    Preferred preferred;
    WebAudio.Provider online;
    private final Map<String,String> ids=new ConcurrentHashMap<>();
    boolean tree(){return address.startsWith("content://");}
    boolean local(){return address.equals("local")||tree();}
    private String documentId(String path)throws IOException{
        if(path.isEmpty())return DocumentsContract.getTreeDocumentId(Uri.parse(address));
        String id=ids.get(path);
        if(id!=null)return id;
        int slash=path.lastIndexOf('/',path.length()-2);
        listTree(path.substring(0,slash+1),new Folder());
        id=ids.get(path);
        if(id==null)throw new IOException("找不到目录，请重新选择");
        return id;
    }
    private void listTree(String path,Folder result)throws IOException{
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(address),documentId(path));
        String[] fields={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
        try(Cursor c=resolver.query(children,fields,null,null,null)){
            if(c==null)throw new IOException("文件夹不可用");
            while(c.moveToNext()){
                String name=c.getString(1);
                if(name==null||name.contains("/"))continue;
                if(Document.MIME_TYPE_DIR.equals(c.getString(2)))name+="/";
                ids.put(path+name,c.getString(0));result.add(name);
                if(result.scanning&&audio(name)){
                    int size=c.getColumnIndex(Document.COLUMN_SIZE),date=c.getColumnIndex(Document.COLUMN_LAST_MODIFIED);
                    if(size>=0&&date>=0)result.version(name,c.getLong(size),c.getLong(date));
                }
            }
        }
    }
    private synchronized CIFSContext context() throws Exception{
        if(ctx==null)ctx=SmbClient.forLibrary(login,pass);
        return ctx;
    }
    SmbFile smb(String relative) throws Exception{
        checkAddress();
        return new SmbFile("smb://"+address+"/"+relative,context());
    }
    Library share(String name){
        return new Library(server(address)+"/"+name,login,pass,null);
    }
    static String ext(String s){int dot=s.lastIndexOf('.');return dot<0?"":s.substring(dot+1).toLowerCase(Locale.ROOT);}
    static boolean audio(String s){return !s.endsWith("/")&&ext(s).matches("dsf|dff|dsd|flac|ape|tak|wav|wv|alac|m4a|aiff|aif|tta|mp3|ogg|opus|aac|wma");}
    static class Folder {
        boolean scanning;
        final Map<String,String> versions=new HashMap<>();
        void version(String name,long size,long date){
            if(size>0&&date>0)versions.put(name,size+"/"+date);
        }
        final ArrayList<String> items=new ArrayList<>();
        final ArrayList<String> lyrics=new ArrayList<>(),cues=new ArrayList<>();
        ArrayList<String> audioFiles(){
            ArrayList<String> names=new ArrayList<>();
            for(String s:items)if(audio(s))names.add(s);
            return names;
        }
        Song song(String id,String dir,String file){
            Song s=new Song(id,dir+file);decorate(s);return s;
        }
        void decorate(Song s){
            s.art=art==null?"":art;
            for(String l:lyrics)if(Song.stem(l).equalsIgnoreCase(s.title)){s.lrc=l;return;}
            for(String l:lyrics)if(Song.stem(l).equalsIgnoreCase(Song.stem(s.file()))){s.lrc=l;return;}
        }
        String art;
        void add(String s){
            if(s.startsWith(".")||s.startsWith("$")||s.contains("\\")||s.contains("/")&&!s.endsWith("/"))return;
            if(audio(s)||s.endsWith("/"))items.add(s);
            else if(ext(s).equals("lrc"))lyrics.add(s);
            else if(ext(s).equals("cue")){items.add(s);cues.add(s);}
            else if(s.matches("(?i)(cover|folder|front|album)\\.(jpg|jpeg|png|webp)"))art=s;
        }
    }
    Folder list(String dir)throws Exception{return list(dir,false);}
    Folder list(String dir,boolean scan)throws Exception{
        Folder f=new Folder();f.scanning=scan;
        if(shares(dir))listShares(f);
        else if(tree())listTree(dir,f);
        else if(local()){
            sandbox.mkdirs();
            File[] files=new File(sandbox,dir).listFiles();
            if(files==null&&scan)throw new IOException("目录不可用");
            if(files!=null)for(File file:files){
                f.add(file.getName()+(file.isDirectory()?"/":""));
                if(scan&&file.isFile())f.version(file.getName(),file.length(),file.lastModified());
            }
        }else try(SmbFile folder=smb(dir)){
            for(SmbFile file:folder.listFiles())try(SmbFile ignored=file){
                String name=file.getName();f.add(name);
                if(scan&&audio(name))try{f.version(name,file.length(),file.lastModified());}catch(IOException ignoredStamp){}
            }
        }
        java.text.Collator order=java.text.Collator.getInstance(Locale.CHINA);
        f.items.sort((a,b)->{
            if(a.endsWith("/")!=b.endsWith("/"))return a.endsWith("/")?-1:1;
            int x=number(a),y=number(b);
            return x==y?order.compare(a,b):Integer.compare(x,y);
        });
        return f;
    }
    static int number(String s){int n=0;for(int i=0;i<Math.min(7,s.length())&&s.charAt(i)>='0'&&s.charAt(i)<='9';i++)n=n*10+s.charAt(i)-48;return n;}
    class Input implements ReadAhead.Source {
        WebAudio web;
        private RandomAccessFile disk;
        private FileInputStream document;
        private SmbRandomAccessFile remote;
        private SmbFile file;
        private final String path;
        private long modified;
        final long size;
        Input(String path)throws Exception{this(path,false);}
        Input(String path,boolean playback)throws Exception{
            this(path,playback,new WebAudio.Session());
        }
        Input(String path,boolean playback,WebAudio.Session network)throws Exception{
            this.path=path;
            if(online!=null){
                if(!playback)throw new IOException();
                web=online.open(path,network);size=web.size;
            }else if(tree()){
                Uri uri=DocumentsContract.buildDocumentUriUsingTree(Uri.parse(address),documentId(path));
                ParcelFileDescriptor p=resolver.openFileDescriptor(uri,"r");
                if(p==null)throw new IOException("无法打开文件");
                document=new ParcelFileDescriptor.AutoCloseInputStream(p);
                try{size=document.getChannel().size();}
                catch(IOException e){document.close();throw e;}
            }else if(local()){
                disk=new RandomAccessFile(new File(sandbox,path),"r");size=disk.length();
            }else{
                file=smb(path);
                try{
                    remote=new SmbRandomAccessFile(file,"r");size=remote.length();
                    if(playback)try{modified=file.lastModified();}catch(IOException ignored){}
                }
                catch(Exception e){close();throw e;}
            }
        }
        public int read(byte[] b,long at,int n)throws IOException{
            if(web!=null)return web.read(b,at,n);
            if(document!=null){document.getChannel().position(at);return document.read(b,0,n);}
            if(disk!=null){disk.seek(at);return disk.read(b,0,n);}
            if(remote==null)throw new IOException("SMB handle unavailable");
            try{remote.seek(at);return remote.read(b,0,n);}
            catch(IOException e){
                if(SmbIssue.of(e)==SmbIssue.DENIED)throw new ReadAhead.Permanent(SmbIssue.DENIED.message(false,false),false);
                throw e;
            }
        }
        public boolean refreshStream(){return web!=null&&web.refreshStream();}
        public void reopen()throws IOException{
            if(web!=null){web.reopen();return;}
            if(local())throw new IOException("Not a network source");
            try{close();}catch(IOException ignored){}
            try{
                file=smb(path);
                remote=new SmbRandomAccessFile(file,"r");
                if(remote.length()!=size||(modified>0&&file.lastModified()!=modified))
                    throw new ReadAhead.Permanent("共享文件已更改，请重新选曲");
            }catch(Exception e){
                try{close();}catch(IOException ignored){}
                if(e instanceof ReadAhead.Permanent)throw (ReadAhead.Permanent)e;
                if(SmbIssue.of(e)==SmbIssue.DENIED)throw new ReadAhead.Permanent(SmbIssue.DENIED.message(false,true),false);
                throw new IOException("SMB reconnect failed",e);
            }
        }
        public void close()throws IOException{
            if(web!=null){web.close();return;}
            try{if(document!=null)document.close();if(disk!=null)disk.close();if(remote!=null)remote.close();}
            finally{remote=null;if(file!=null)file.close();file=null;}
        }
    }
    String text(String path)throws Exception{
        byte[] bytes=small(path,1024*1024);
        return bytes==null?"":Song.decode(bytes);
    }
    ArrayList<Song> cue(String id,String dir,Folder f,String cue,android.content.SharedPreferences prefs)throws Exception{
        byte[] raw=small(dir+cue,1024*1024);
        if(raw==null)throw new IOException();
        String selection=prefs.getString(CueText.key(id,dir+cue),"");
        return split(id,dir,f,CueText.read(raw,f.audioFiles(),selection));
    }
    ArrayList<Song> split(String id,String dir,Folder f,CueText decoded){
        ArrayList<Song> songs=Song.cue(id,dir,f.audioFiles(),decoded.text);
        for(Song s:songs)f.decorate(s);
        return songs;
    }
    byte[] cover(String path)throws Exception{return small(path,6*1024*1024);}
    byte[] small(String path,int limit)throws Exception{
        try(Input in=new Input(path)){
            if(in.size<=0||in.size>limit)return null;
            byte[] data=new byte[(int)in.size];
            byte[] chunk=new byte[Math.min(65536,data.length)];
            for(int at=0;at<data.length;){
                int n=in.read(chunk,at,Math.min(chunk.length,data.length-at));
                if(n<=0)throw new EOFException();
                System.arraycopy(chunk,0,data,at,n);at+=n;
            }
            return data;
        }
    }
}
