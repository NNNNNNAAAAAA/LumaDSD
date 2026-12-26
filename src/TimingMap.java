package net.lumadsd.tv;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** A bounded, text-free map of timestamp -> UTF-16 boundary in the primary line. */
final class TimingMap {
    static final int LIMIT=65536;
    private static final int MAGIC=0x4c544d31;
    private final byte[] key;
    final String name;
    private final int[] lengths;
    private final long[] starts;
    private final Lrc original;

    TimingMap(String title,String artist,long duration,long origin,Lrc lrc)throws IOException{
        this(title,artist,duration,origin,lrc,false);
    }
    TimingMap(String title,String artist,long duration,long origin,Lrc lrc,boolean ai)throws IOException{
        original=lrc;
        lengths=new int[lrc.lines.size()];
        starts=new long[lengths.length];
        MessageDigest hash=sha();
        DataOutputStream id=new DataOutputStream(new DigestOutputStream(new OutputStream(){
            public void write(int b){}
            public void write(byte[] b,int off,int len){}
        },hash));
        id.writeInt(MAGIC);
        if(ai)field(id,"voice-onset-v1");
        field(id,title.trim());field(id,artist.trim());
        id.writeLong((duration+500)/1000);id.writeLong(origin);id.writeLong(lrc.offset);
        for(int i=0;i<lengths.length;i++){
            Lrc.Line line=lrc.lines.get(i);
            starts[i]=line.at;
            int end=line.text.indexOf('\n');
            lengths[i]=end<0?line.text.length():end;
            id.writeLong(line.at);field(id,line.text.substring(0,lengths[i]));
        }
        key=hash.digest();
        StringBuilder s=new StringBuilder();
        for(byte b:key)s.append(Integer.toHexString((b&255)+256).substring(1));
        name=(ai?"ai1-":"")+s+".ltm";
    }
    private static void field(DataOutputStream out,String s)throws IOException{
        byte[] raw=s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(raw.length);out.write(raw);
    }
    private static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private boolean valid(int i,long time,int pos){
        if(pos<0||pos>lengths[i]||time<starts[i]||time>starts[i]+120000||
                i+1<starts.length&&time>starts[i+1]+1000)return false;
        return pos==lengths[i]||!Character.isLowSurrogate(original.lines.get(i).text.charAt(pos));
    }
    byte[] encode()throws IOException{
        if(!original.words)return null;
        return encode(null);
    }
    byte[] encode(Map<Integer,TreeMap<Long,Integer>> estimates)throws IOException{
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(buf);
        out.writeInt(MAGIC);out.write(key);
        for(int i=0;i<lengths.length;i++){
            Lrc.Line line=original.lines.get(i);
            TreeMap<Long,Integer> spans=estimates==null?(line.words?line.spans:null):estimates.get(i);
            if(spans==null)continue;
            if(buf.size()+4+6L*spans.size()+32>LIMIT)return null;
            int last=-1;
            for(Map.Entry<Long,Integer> point:spans.entrySet()){
                if(point.getValue()<last||!valid(i,point.getKey(),point.getValue()))return null;
                last=point.getValue();
            }
            out.writeShort(i);out.writeShort(spans.size());
            for(Map.Entry<Long,Integer> point:spans.entrySet()){
                out.writeInt(point.getKey().intValue());out.writeShort(point.getValue());
            }
        }
        if(buf.size()==36)return null;
        out.write(sha().digest(buf.toByteArray()));
        return buf.toByteArray();
    }
    // Validate the entire object before changing a single displayed line.
    Map<Integer,TreeMap<Long,Integer>> decode(byte[] data)throws IOException{
        if(data.length<84||data.length>LIMIT)throw new IOException();
        int n=data.length-32;
        MessageDigest hash=sha();hash.update(data,0,n);
        if(!Arrays.equals(hash.digest(),Arrays.copyOfRange(data,n,data.length)))throw new IOException();
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(data,0,n));
        if(in.readInt()!=MAGIC)throw new IOException();
        byte[] id=new byte[32];in.readFully(id);
        if(!Arrays.equals(key,id))throw new IOException();
        Map<Integer,TreeMap<Long,Integer>> rows=new TreeMap<>();
        int previous=-1;
        while(in.available()>0){
            int i=in.readUnsignedShort(),count=in.readUnsignedShort();
            if(i<=previous||i>=lengths.length||count<2||count*6>in.available())throw new IOException();
            previous=i;
            TreeMap<Long,Integer> points=new TreeMap<>();
            for(int j=0;j<count;j++){
                long time=in.readInt();int pos=in.readUnsignedShort();
                if(!valid(i,time,pos)||j>0&&(time<=points.lastKey()||pos<points.lastEntry().getValue()))throw new IOException();
                points.put(time,pos);
            }
            if(points.firstEntry().getValue()>=points.lastEntry().getValue())throw new IOException();
            rows.put(i,points);
        }
        return rows;
    }
    static boolean apply(Lrc lrc,Map<Integer,TreeMap<Long,Integer>> rows,int current){
        boolean changed=false;
        for(Map.Entry<Integer,TreeMap<Long,Integer>> row:rows.entrySet()){
            int i=row.getKey();
            Lrc.Line line=lrc.lines.get(i);
            if(line.words||i==current)continue;
            line.spans.clear();line.spans.putAll(row.getValue());
            line.words=lrc.words=changed=true;
        }
        return changed;
    }
}
