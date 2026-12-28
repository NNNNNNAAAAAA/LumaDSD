package net.lumadsd.tv;

import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** References are relative to a saved library. CUE boundaries are in milliseconds. */
final class Song {
    final String id,path;
    String title,artist="",album="",genre="",art="",lrc="";
    // Properties of the original stream, never the Android mixer or receiver.
    int channels,sampleRate,bitDepth;
    void copyAudio(Song other){
        channels=other.channels;sampleRate=other.sampleRate;bitDepth=other.bitDepth;
    }
    long from,to;
    boolean cue;
    // Keep only the fields whose display differs from the decoded MP3 metadata.
    private String[] originalTags;
    private boolean originalMode;
    Song(String id,String path){
        this.id=id;this.path=path;
        title=stem(file());
    }
    String key(){return id+"|"+(cue?"c":"f")+from+"|"+path;}
    String file(){return path.substring(path.lastIndexOf('/')+1);}
    // One CUE frame is 40 ticks at 3000 Hz. Recover it from the stored millisecond
    // index without changing the existing database keys, playlists or bookmarks.
    static long cueTicks(long ms){return ((ms*75+500)/1000)*40;}
    long seekTicks(long absoluteMs){
        return cue?cueTicks(from)+(absoluteMs-from)*3:absoluteMs*3;
    }
    long frameLimit(long offset,int rate){
        return (cueTicks(to)*rate+1500)/3000-(seekTicks(from+offset)*rate+1500)/3000;
    }
    boolean followedBy(Song next){
        return cue&&to>from&&next!=null&&next.cue&&to==next.from&&
            id.equals(next.id)&&path.equals(next.path);
    }
    String dir(){return path.substring(0,path.lastIndexOf('/')+1);}
    static String stem(String file){int i=file.lastIndexOf('.');return i>0?file.substring(0,i):file;}
    String label(){return (artist.isEmpty()?"":artist+"  ·  ")+title;}
    boolean mp3(){return !cue&&path.regionMatches(true,path.length()-4,".mp3",0,4);}
    boolean repaired(){return originalTags!=null;}
    boolean original(){return originalMode;}
    String tagKey(){
        return "rawTag."+UUID.nameUUIDFromBytes(key().getBytes(StandardCharsets.UTF_8));
    }
    String rawTag(int n){
        if(originalTags!=null&&originalTags[n]!=null)return originalTags[n];
        return n==0?title:n==1?artist:album;
    }
    void setTag(int n,String raw){
        String display=mp3()?TagText.repair(raw,path):raw;
        if(!display.equals(raw)){
            if(originalTags==null)originalTags=new String[3];
            originalTags[n]=raw;
        }else if(originalTags!=null){
            originalTags[n]=null;
            if(originalTags[0]==null&&originalTags[1]==null&&originalTags[2]==null)originalTags=null;
        }
        String value=originalMode?raw:display;
        if(n==0)title=value;else if(n==1)artist=value;else album=value;
    }
    void original(boolean useRaw){
        originalMode=useRaw;
        if(originalTags!=null)for(int i=0;i<3;i++)if(originalTags[i]!=null)setTag(i,originalTags[i]);
    }
    void copyTags(Song other){
        originalMode=other.originalMode;
        for(int i=0;i<3;i++)setTag(i,other.rawTag(i));
    }
    String format(){return file().substring(file().lastIndexOf('.')+1).toUpperCase(Locale.ROOT);}
    static String decode(byte[] b){
        if(b.length>=2&&((b[0]==-1&&b[1]==-2)||(b[0]==-2&&b[1]==-1)))return new String(b,StandardCharsets.UTF_16);
        String s=new String(b,StandardCharsets.UTF_8);
        if(s.contains("\ufffd"))s=new String(b,Charset.forName("GB18030"));
        return s.startsWith("\ufeff")?s.substring(1):s;
    }
    private static final Pattern FILE=Pattern.compile("(?i)^FILE\\s+(?:\"([^\"]+)\"|(.+?))\\s+\\S+$");
    private static final Pattern INDEX=Pattern.compile("(?i)^INDEX\\s+01\\s+(\\d{1,5}):(\\d\\d):(\\d\\d)$");
    // Rippers sometimes append their signature to PERFORMER. Keep real duet credits.
    private static final Pattern COLLECTOR=Pattern.compile("[/／;；、][^/／;；、\\r\\n]{1,24}(?:收藏|珍藏)\\s*$");
    static String cueArtist(String raw){
        Matcher suffix=COLLECTOR.matcher(raw);
        if(!suffix.find())return raw;
        String performers=raw.substring(0,suffix.start()).trim();
        return performers.isEmpty()?raw:performers;
    }
    static ArrayList<Song> cue(String id,String dir,List<String> files,String text){
        ArrayList<Song> songs=new ArrayList<>();
        String file=null,artist="",album="",trackArtist="",trackTitle="",genre="",trackGenre="";
        boolean track=false;
        for(String raw:text.split("\\r?\\n")){
            String line=raw.trim();
            Matcher f=FILE.matcher(line),i=INDEX.matcher(line);
            if(f.matches()){
                String named=f.group(1)==null?f.group(2):f.group(1);
                file=null;track=false;
                // Never follow absolute paths or traverse outside the listed directory.
                if(named.contains("/")||named.contains("\\"))continue;
                for(String s:files)if(named.equalsIgnoreCase(s)){file=s;break;}
                if(file==null){
                    for(String s:files)if(stem(named).equalsIgnoreCase(stem(s))){
                        if(file!=null){file=null;break;}file=s;
                    }
                }
            }else if(line.regionMatches(true,0,"TRACK ",0,6)){
                track=line.toUpperCase(Locale.ROOT).endsWith(" AUDIO");trackArtist=artist;trackTitle="";trackGenre=genre;
            }else if(line.regionMatches(true,0,"REM GENRE ",0,10)){
                String v=line.substring(10).trim().replaceAll("^\"|\"$","");
                if(track)trackGenre=v;else genre=v;
            }else if(line.regionMatches(true,0,"PERFORMER ",0,10)){
                String v=line.substring(10).trim().replaceAll("^\"|\"$","");
                if(track)trackArtist=v;else artist=v;
            }else if(line.regionMatches(true,0,"TITLE ",0,6)){
                String v=line.substring(6).trim().replaceAll("^\"|\"$","");
                if(track)trackTitle=v;else album=v;
            }else if(track&&file!=null&&i.matches()){
                int sec=Integer.parseInt(i.group(2)),frame=Integer.parseInt(i.group(3));
                if(sec>=60||frame>=75)continue;
                Song s=new Song(id,dir+file);s.cue=true;
                s.from=(Long.parseLong(i.group(1))*60+sec)*1000+Math.round(frame*1000.0/75);
                s.title=trackTitle.isEmpty()?"Track "+(songs.size()+1):trackTitle;
                s.artist=cueArtist(trackArtist.trim().isEmpty()?artist:trackArtist);s.album=album;s.genre=trackGenre;
                if(!songs.isEmpty()){
                    Song prev=songs.get(songs.size()-1);
                    if(prev.path.equals(s.path)){
                        if(s.from<=prev.from)continue;
                        prev.to=s.from;
                    }
                }
                songs.add(s);track=false;
            }
        }
        return songs;
    }
}
