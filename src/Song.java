package net.lumadsd.tv;

import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** References are relative to a saved library. CUE boundaries are in milliseconds. */
final class Song {
    final String id,path;
    String title,artist="",album="",genre="",art="",lrc="";
    long from,to;
    boolean cue;
    Song(String id,String path){
        this.id=id;this.path=path;
        title=stem(file());
    }
    String key(){return id+"|"+(cue?"c":"f")+from+"|"+path;}
    String file(){return path.substring(path.lastIndexOf('/')+1);}
    String dir(){return path.substring(0,path.lastIndexOf('/')+1);}
    static String stem(String file){int i=file.lastIndexOf('.');return i>0?file.substring(0,i):file;}
    String label(){return (artist.isEmpty()?"":artist+"  ·  ")+title;}
    String format(){return file().substring(file().lastIndexOf('.')+1).toUpperCase(Locale.ROOT);}
    static String decode(byte[] b){
        if(b.length>=2&&((b[0]==-1&&b[1]==-2)||(b[0]==-2&&b[1]==-1)))return new String(b,StandardCharsets.UTF_16);
        String s=new String(b,StandardCharsets.UTF_8);
        if(s.contains("\ufffd"))s=new String(b,Charset.forName("GB18030"));
        return s.startsWith("\ufeff")?s.substring(1):s;
    }
    private static final Pattern FILE=Pattern.compile("(?i)^FILE\\s+(?:\"([^\"]+)\"|(.+?))\\s+\\S+$");
    private static final Pattern INDEX=Pattern.compile("(?i)^INDEX\\s+01\\s+(\\d{1,5}):(\\d\\d):(\\d\\d)$");
    static ArrayList<Song> cue(String id,String dir,List<String> files,String text){
        ArrayList<Song> songs=new ArrayList<>();
        String file=null,artist="",album="",trackArtist="",trackTitle="";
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
                track=line.toUpperCase(Locale.ROOT).endsWith(" AUDIO");trackArtist=artist;trackTitle="";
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
                s.artist=trackArtist;s.album=album;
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
