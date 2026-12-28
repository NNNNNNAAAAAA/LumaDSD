package net.lumadsd.tv;

import okhttp3.HttpUrl;
import java.io.IOException;
import java.util.*;
import java.util.regex.*;

/** Read pasted share messages without accessing the clipboard or visiting links. */
final class SourceLinks {
    static final int MAX_LINKS=12;
    private static final Pattern START=Pattern.compile(
        "(?i)(?<![a-z0-9._@/?=&%-])(?:https://|(?=(?:(?:www\\.)?jianguoyun\\.com/p/|1drv\\.ms/|onedrive\\.live\\.com/)))"+
        "[^\\s\\p{Z}\\p{C}<>\"'‘’“”【】《》、，。；：！？（）]+");
    private static final Pattern SEPARATORS=Pattern.compile(
        "(?i)[,;|](?=(?:https://|(?:www\\.)?jianguoyun\\.com/p/|1drv\\.ms/|onedrive\\.live\\.com/))");
    private static final Pattern SCRIPT=Pattern.compile(
        "(?m)^[ \\t]*(?:#EXT|[/{]|\\[(?=\\s*[{\"\\]])|(?:const|let|var|function|import|export|return)\\b|(?:fetch|require|request)\\s*\\(|module\\.|LUMA-ENC/)");
    static final class Link {
        final String address,provider;
        final boolean source;
        Link(String text)throws IOException{
            HttpUrl u=WebAudio.url(text);
            String host=u.host();
            if(("www.jianguoyun.com".equals(host)||"jianguoyun.com".equals(host))&&u.encodedPath().startsWith("/p/")){
                if(!u.encodedPath().matches("/p/[a-zA-Z0-9_-]{8,128}/?"))throw new IOException();
                u=u.newBuilder().host("www.jianguoyun.com").encodedPath(u.encodedPath().replaceFirst("/$",""))
                    .query(null).fragment(null).build();
                provider="坚果云";source=true;
            }else if("1drv.ms".equals(host)||"onedrive.live.com".equals(host)){
                provider="OneDrive";source=true;
            }else{
                provider=host;
                source=u.encodedPath().toLowerCase(Locale.ROOT).matches(".*\\.(?:js|json|m3u|luma|enc)");
            }
            address=u.newBuilder().fragment(null).build().toString();
        }
    }
    final List<Link> items=new ArrayList<>();
    int duplicates,invalid;
    String summary(){
        if(items.isEmpty())return "";
        Set<String> names=new LinkedHashSet<>();
        for(Link item:items)names.add(item.provider);
        String note="识别到 "+items.size()+" 个链接 · "+String.join("、",names);
        if(duplicates>0)note+="\n已合并 "+duplicates+" 个重复链接";
        if(invalid>0)note+="\n已忽略 "+invalid+" 个无效或无关链接";
        return note;
    }
    static SourceLinks extract(String raw,boolean paste)throws IOException{
        SourceLinks result=new SourceLinks();
        // Preserve script data, playlist entries and encrypted files pasted as content.
        if(raw.length()>MAX_LINKS*8500){
            if(paste)return result;
            throw new IOException("粘贴内容过长，请分批导入");
        }
        if(SourceEnvelope.locked(raw)||SCRIPT.matcher(raw).find()||raw.contains("=>")||raw.contains("/*")||
                raw.contains("{")||raw.contains("}"))return result;
        Set<String> seen=new HashSet<>();
        String input=SEPARATORS.matcher(raw).replaceAll(" ");
        Matcher matcher=START.matcher(input);
        while(matcher.find()){
            if(matcher.end()-matcher.start()>8192){result.invalid++;continue;}
            String value=matcher.group();
            if(value.indexOf('?')<0)value=value.replaceFirst("[,;.!]+$","");
            if(value.endsWith(")")&&!value.contains("(")||value.endsWith("]")&&!value.contains("[")){
                value=value.substring(0,value.length()-1);
            }
            if(!value.regionMatches(true,0,"https://",0,8))value="https://"+value;
            Link link;
            try{link=new Link(value);}
            catch(IOException bad){result.invalid++;continue;}
            if(!link.source){
                // Bare audio links in the content editor belong to the playlist parser.
                if(paste){result.invalid++;continue;}
                boolean start=matcher.start()==0||Character.isWhitespace(input.charAt(matcher.start()-1));
                if(!start&&input.charAt(matcher.start()-1)!=':'&&input.charAt(matcher.start()-1)!='：'){result.invalid++;continue;}
            }
            if(!seen.add(link.address)){result.duplicates++;continue;}
            if(result.items.size()==MAX_LINKS)throw new IOException("一次最多导入 "+MAX_LINKS+" 个音源，请分批粘贴");
            result.items.add(link);
        }
        return result;
    }
}
