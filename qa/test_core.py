"""Run the platform-independent music tests with JDK 21. No network or audio devices."""
from pathlib import Path
import subprocess
import tempfile
import os

root = Path(__file__).resolve().parents[1]
test = r'''
package net.lumadsd.tv;
import java.util.*;
import java.nio.*;
import java.nio.charset.*;
class CoreTest {
    static byte[] signal(int rate){
        ByteBuffer data=ByteBuffer.allocate(rate*4*2).order(ByteOrder.LITTLE_ENDIAN);
        Random random=new Random(14);
        double[] starts={.4,.74,1.42,1.69,2.38,2.83};
        int[] pitch={255,190,302,215,258,198};
        for(int i=0;i<rate*4;i++){
            double t=i/(double)rate;
            double v=.015*Math.sin(t*2*Math.PI*145)+.005*random.nextGaussian();
            for(int j=0;j<starts.length;j++){
                double dt=t-starts[j],len=j+1<starts.length?starts[j+1]-starts[j]-.07:.3;
                if(dt<0||dt>len)continue;
                double x=2*Math.PI*pitch[j]*dt;
                v+=.2*Math.min(1,Math.min(dt/.04,(len-dt)/.04))*(Math.sin(x)+.7*Math.sin(2*x)+.3*Math.sin(5*x));
            }
            data.putShort((short)(v*30000));
        }
        return data.array();
    }
    static void slowLine(){
        Lrc lrc=Lrc.parse("[offset:100]\n[00:00.50]甲乙丙丁戊己\n[00:04.55]下一句");
        int[] starts={500,1160,1820,2480,3140,3800};
        int[] complete={0},partial={0};
        VoiceAlign a=new VoiceAlign(lrc,7000,0,(index,row,done)->{
            if(index!=0)return;
            if(done){
                complete[0]++;
                for(int j=0;j<starts.length;j++)assert row.get((long)starts[j])==j:row;
            }else if(row.containsKey(2480L)){
                partial[0]++;
                assert row.lastKey()>3700:row;
            }
        });
        for(int ms=0;ms<4500;ms+=20){
            boolean peak=false,voice=false;
            for(int t:starts){
                peak|=ms==t+20;
                voice|=ms>=t&&ms<t+550;
            }
            a.frame(ms,peak?.98f:0,voice?.99f:.01f);
        }
        assert complete[0]==1&&partial[0]>0;
        // Steady beats without sustained voicing must never produce a reusable line.
        a.reset();
        for(int ms=0;ms<4500;ms+=20)a.frame(ms,ms%300==0?.99f:.01f,ms%300==0?.99f:.01f);
        assert complete[0]==1;
        int[] updates=new int[3];
        VoiceAlign preview=new VoiceAlign(lrc,7000,0,new VoiceAlign.Result(){
            public void row(int i,TreeMap<Long,Integer> row,boolean done){updates[done?1:0]++;}
            public void discard(int i){updates[2]++;}
        });
        // A seek interrupts the first preview. One isolated peak in the next pass
        // is not enough to commit a six-character line.
        for(int end:new int[]{1600,4500}){
            for(int ms=0;ms<end;ms+=20)preview.frame(ms,ms==1180?.99f:0,.90f);
            preview.reset();
        }
        assert updates[0]>0&&updates[1]==0&&updates[2]==2:Arrays.toString(updates);
    }
    static void responsiveKaraoke(){
        // Move the peak across all five phases of the original 100 ms preview cycle.
        for(int phase=0;phase<5;phase++){
            long target=660+20*phase;
            int[] now={0},first={-1};
            Lrc l=Lrc.parse("[00:00.50]甲乙丙丁戊己\n[00:02.30]下一句");
            VoiceAlign a=new VoiceAlign(l,3500,0,(index,row,done)->{
                if(!done&&first[0]<0&&row.containsKey(target))first[0]=now[0];
            });
            for(int t=0;t<=1700;t+=20){
                now[0]=t;
                a.frame(t,t==target+20?.99f:0,t>=500?.98f:.02f);
            }
            assert first[0]-target==40:first[0];
        }
        Lrc mixed=Lrc.parse("[offset:30]\n[00:01]一二\n[00:02]<00:02>真<00:02.5>词<00:02.980>\n[00:03]三四\n[00:03.050]五六");
        BitSet eligible=new BitSet();eligible.set(0,4);
        AiDisplay view=new AiDisplay(mixed,eligible,60);
        assert view.index(909)==-1&&view.index(910)==0;
        assert view.index(1969)==0&&view.index(1970)==1&&view.advance(1)==0;
        assert view.advance(2)==20&&view.index(2949)==1&&view.index(2950)==2;
        assert view.advance(3)==25&&view.index(2994)==2&&view.index(2995)==3;
        assert mixed.lines.get(0).at==1000&&mixed.index(910)==-1&&mixed.align(0,970,0)==0;
        view.setLead(-60);
        assert view.index(1029)==-1&&view.index(1030)==0&&view.advance(2)==-25;
        view.setLead(0);assert view.index(969)==-1&&view.index(970)==0;
        // An imported real timeline immediately supersedes estimates.
        view.setLead(60);mixed.lines.get(0).words=true;assert view.index(910)==-1;
        Lrc tail=Lrc.parse("[00:01]<00:01>真<00:01.96>词\n[00:02]三四");
        AiDisplay limited=new AiDisplay(tail,eligible,999);
        assert limited.advance(1)==0&&limited.index(1999)==0;
        assert AiDisplay.limit(201)==200&&AiDisplay.limit(-201)==-200;
        Lrc.Line fast=new Lrc.Line(0);fast.text="abcdefghij";fast.words=true;
        fast.spans.put(0L,0);fast.spans.put(250L,10);
        assert view.progress(0,fast,0,500)==0;
        assert view.progress(0,fast,125,500)==5;
        assert view.progress(0,fast,250,500)==10;
        assert view.progress(0,fast,25,500)==1;
        Lrc.Line revised=new Lrc.Line(0);revised.text=fast.text;revised.words=true;
        revised.spans.put(0L,0);revised.spans.put(150L,10);
        float before=view.progress(0,revised,45,500);
        assert before>=1&&before<3&&before==view.progress(0,revised,45,500);
        assert view.progress(0,revised,105,500)==7;
        assert view.progress(0,fast,125,500)==7;
        assert view.progress(0,fast,250,500)==10;
        assert view.progress(1,fast,0,500)==0;
        System.out.println("PASS: early AI preview, mixed timelines, compact lines, rapid words, revisions and rewind");
    }
    static void voice(){
        slowLine();responsiveKaraoke();
        int rate=44100;
        Lrc lrc=Lrc.parse("[00:00.40]甲乙丙丁戊己\n[00:03.40]下一句");
        List<TreeMap<Long,Integer>> rows=new ArrayList<>();
        int[] live={0};
        VoiceAlign a=new VoiceAlign(lrc,4000,0,(i,row,done)->{
            if(done)rows.add(row);else live[0]++;
        });
        VoiceNet net=new VoiceNet(a);
        net.reset(0);
        ByteBuffer pcm=ByteBuffer.wrap(signal(rate)).order(ByteOrder.LITTLE_ENDIAN);
        for(int offset=0;offset<pcm.capacity();offset+=4096){
            pcm.limit(Math.min(pcm.capacity(),offset+4096)).position(offset);
            net.accept(pcm,rate,2,16);
        }
        assert rows.size()==1&&live[0]>0:rows;
        TreeMap<Long,Integer> spans=rows.get(0);
        System.out.println("Synthetic attacks "+spans);
        int[] goal={400,740,1420,1690,2380,2830};
        long err=0,grid=0;
        for(int j=1;j<goal.length;j++){
            long start=-1;
            for(Map.Entry<Long,Integer> e:spans.entrySet())if(e.getValue()==j)start=e.getKey();
            assert start>0;
            err+=Math.abs(start-goal[j]);
            grid+=Math.abs(400+Math.round(j*2160./6)-goal[j]);
        }
        System.out.println("Mean onset error "+err/5+" ms vs "+grid/5+" ms for simulated grid");
        assert err<grid;
        for(int bits:new int[]{0,16,24,32}){
            int hz=bits==0?192000:48000;
            int width=bits==0?4:bits/8;
            ByteBuffer mono=ByteBuffer.wrap(signal(hz)).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer mix=ByteBuffer.allocate(4*hz*width*2).order(ByteOrder.LITTLE_ENDIAN);
            while(mono.hasRemaining()){
                short sample=mono.getShort();
                for(int channel=0;channel<2;channel++){
                    if(bits==0)mix.putFloat(sample/32768f);
                    else if(bits==32)mix.putInt(sample<<16);
                    else{if(bits==24)mix.put((byte)0);mix.putShort(sample);}
                }
            }
            rows.clear();a.reset();net.reset(0);
            mix.flip();net.accept(mix,hz,width*2,bits);
            assert rows.size()==1&&rows.get(0).lastEntry().getValue()==6:bits;
            assert mix.position()==0;
        }
        rows.clear();a.reset();net.reset(1100);
        net.accept(ByteBuffer.wrap(signal(rate)).order(ByteOrder.LITTLE_ENDIAN),rate,2,16);
        assert rows.isEmpty():"partial seek";
        rows.clear();a.reset();net.reset(0);
        net.accept(ByteBuffer.allocate(rate*8),rate,2,16);
        assert rows.isEmpty();
        assert VoiceAlign.units("作词：测试")==null;
        assert Arrays.equals(VoiceAlign.units("你好 world!\nHello"),new int[]{0,1,3,9});
        assert VoiceAlign.units("啊")==null;
    }

    static void discovery(){
        List<Song> cue=Song.cue("nas","",List.of("disc.flac"),"REM GENRE \"Classical\"\nFILE \"disc.flac\" WAVE\n"+
            " TRACK 01 AUDIO\n INDEX 01 00:00:00\n TRACK 02 AUDIO\n REM GENRE Jazz\n INDEX 01 03:00:00\n"+
            " TRACK 03 AUDIO\n INDEX 01 06:00:00");
        assert cue.size()==3&&cue.get(0).genre.equals("Classical")&&cue.get(1).genre.equals("Jazz")&&cue.get(2).genre.equals("Classical");
        cue.get(0).channels=6;cue.get(0).bitDepth=24;cue.get(0).sampleRate=96000;
        ArrayList<Song> data=new ArrayList<>(cue);
        Song local=new Song("local","粤语/夏.dsf");local.genre="Rock / 流行; Hard Rock";
        Song online=new Song("web","token/classical/abc");online.artist="A";online.genre="搖滾";
        Song latin=new Song("local","English/Track.tak");latin.genre="R&B";
        Song absent=new Song("local","popular/photograph.mp3");absent.title="Jazz";
        Song other=new Song("local","track.flac");other.genre="Unusual";
        Song hidden=new Song("disabled","track.dff");
        Collections.addAll(data,local,online,latin,absent,other,hidden);
        Map<String,Integer> ids=Map.of("local",Discovery.LOCAL,"nas",Discovery.SMB,"web",Discovery.ONLINE);
        Map<String,String[]> artists=new HashMap<>();
        Discovery d=new Discovery(data,ids,artists);
        assert d.size(0)==8&&d.size(1)==4&&d.size(2)==3&&d.size(3)==1;
        assert d.group(0,Discovery.Tile.ROCK).equals(List.of(local,online));
        assert d.group(0,Discovery.Tile.POP).equals(List.of(local));
        assert d.group(0,Discovery.Tile.RNB).equals(List.of(latin));
        assert d.group(0,Discovery.Tile.UNKNOWN).equals(List.of(absent));
        assert d.group(0,Discovery.Tile.OTHER).equals(List.of(other));
        assert d.group(0,Discovery.Tile.ENGLISH).equals(List.of(latin));
        assert d.group(0,Discovery.Tile.CANTONESE).equals(List.of(local));
        assert d.group(0,Discovery.Tile.DSD).equals(List.of(local));
        assert d.group(0,Discovery.Tile.TAK).equals(List.of(latin));
        assert d.group(0,Discovery.Tile.CLASSIC).size()==2;
        assert d.group(0,Discovery.Tile.SURROUND).equals(List.of(cue.get(0)));
        assert d.group(0,Discovery.Tile.HIRES).equals(List.of(cue.get(0)));
        assert d.group(0,Discovery.Tile.CUE).equals(cue);
        assert d.tiles(3,5,true).isEmpty()&&!d.tiles(1,0,false).contains(Discovery.Tile.PERSONAL);
        Discovery adjusted=new Discovery(data,ids,artists,Set.of(),Map.of(local.key(),"FOLK"));
        assert adjusted.group(0,Discovery.Tile.ROCK).equals(List.of(online));
        assert adjusted.group(0,Discovery.Tile.FOLK).equals(List.of(local));
        assert adjusted.group(0,Discovery.Tile.DSD).equals(List.of(local))&&adjusted.group(0,Discovery.Tile.CANTONESE).equals(List.of(local));
        assert local.genre.equals("Rock / 流行; Hard Rock");
        data.clear();
        for(int i=0;i<200;i++){
            Song s=new Song(i%2==0?"local":"nas",i+".flac");
            s.title="选段 "+i;s.artist="歌手 "+i%40;s.album="唱片 "+i%50;s.genre=i%7==0?"Jazz":"Pop";
            artists.put(s.artist,new String[]{s.artist});data.add(s);
        }
        Song dup=new Song("nas","second.flac");
        dup.title=data.get(0).title;dup.artist=data.get(0).artist;data.add(dup);
        d=new Discovery(data,ids,artists);
        Discovery.Profile p=new Discovery.Profile(Set.of(data.get(7).key()),Set.of("歌手 0"),
            new String[]{data.get(7).key()},Map.of(data.get(40).key(),-1,data.get(80).key(),3));
        Discovery.Mix first=d.mix(0,Discovery.Tile.PERSONAL,p,7,null,"");
        assert first.tracks.size()==30&&first.reason.size()==30;
        assert first.tracks.get(0).artist.equals("歌手 0");
        assert !first.tracks.contains(data.get(40))&&!first.tracks.contains(data.get(7));
        assert first.tracks.stream().map(s->s.title).distinct().count()==30;
        assert first.tracks.stream().map(s->s.artist).distinct().count()>=20;
        assert first.tracks.equals(d.mix(0,Discovery.Tile.PERSONAL,p,7,null,"").tracks);
        Discovery.Mix more=d.mix(0,Discovery.Tile.PERSONAL,p,14,first,"");
        assert Collections.disjoint(first.tracks,more.tracks);
        assert d.mix(1,Discovery.Tile.RANDOM,Discovery.Profile.empty(),17,null,"").tracks.stream().allMatch(s->s.id.equals("local"));
        assert d.mix(3,Discovery.Tile.RANDOM,p,17,null,"").tracks.isEmpty();
        Song duet=new Song("nas","duet.flac");duet.artist="歌手 0/歌手 2";duet.genre="Rock";
        data.add(duet);artists.put(duet.artist,new String[]{"歌手 0","歌手 2"});
        Discovery exclude=new Discovery(data,ids,artists,Set.of("歌手 0"));
        assert exclude.excludedCount[0]==7&&exclude.size(0)==data.size()-7;
        assert exclude.group(0,Discovery.Tile.ROCK).isEmpty();
        assert exclude.group(0,Discovery.Tile.RANDOM).stream().anyMatch(s->s.artist.equals("歌手 2"));
        for(Discovery.Tile tile:List.of(Discovery.Tile.PERSONAL,Discovery.Tile.RANDOM,Discovery.Tile.FRESH)){
            for(Song s:exclude.mix(0,tile,p,39,null,"").tracks)assert !s.artist.startsWith("歌手 0");
        }
        System.out.println("PASS: discovery, metadata, scope, cold start, personalization, rotation and diversity");
    }
    public static void main(String[] args) throws Exception {
        discovery();
        voice();
        SourceHealth health=new SourceHealth();
        health.result("a","tx","offline",1);
        assert health.paused("a",2).isEmpty();
        health.result("a","tx","offline",5);
        assert health.paused("a",6).equals(Collections.singletonList("tx"));
        assert health.paused("b",6).isEmpty()&&health.paused("a",120005).isEmpty();
        health.result("a","tx","limited",120100);
        assert health.paused("a",720099).size()==1&&health.paused("a",720100).isEmpty();
        health.result("a","tx","ok",721000);
        for(int i=0;i<5;i++)health.result("a","tx","miss",721001+i);
        assert health.paused("a",721006).isEmpty();
        Song candidate=new Song("library","album.flac");candidate.title="一眼万年";candidate.artist="甲 / 乙";candidate.album="专辑";
        assert Recording.matches(candidate,"一眼万年","乙&甲","专辑",200000);
        assert !Recording.matches(candidate,"一眼万年","乙&甲","现场专辑",200000);
        assert !Recording.matches(candidate,"一眼万年","乙","专辑",200000);
        assert !Recording.matches(candidate,"一眼万年","乙&甲","专辑",0);
        assert !Recording.matches(candidate,"一眼万年 (Live)","乙&甲","专辑",200000);
        assert Recording.time(200000,202000)&&!Recording.time(200000,202001);
        assert Recording.lossless("alac")&&!Recording.lossless("aac");
        System.out.println("PASS: health isolation, cooldown, lossless version matching");
        String source="/**\n * @version 1.0.2\n */\nmodule.exports={version:'9.0.0'}";
        assert SourceFeed.version(source).equals("1.0.2");
        assert SourceFeed.version("module.exports={version:'1.4'}").equals("1.4");
        assert SourceFeed.version("#EXTM3U").isEmpty();
        assert SourceFeed.older("2.10.0","2.9");
        assert !SourceFeed.older("2.10","2.10.0");
        assert !SourceFeed.older("2.9.9","2.10");
        assert !SourceFeed.older("","1.2.3");
        assert !SourceFeed.digest(source).equals(SourceFeed.digest(source+";"));
        assert SourceFeed.digest(source).equals(SourceFeed.digest("\ufeff"+source.replace("\n","\r\n")+"\n"));
        assert SourceFeed.due(SourceFeed.DAY+1,1)&&!SourceFeed.due(SourceFeed.DAY,1);
        assert SourceFeed.due(123,0)&&SourceFeed.due(10,11);
        System.out.println("PASS: subscription change detection, metadata, rollback checks, clock and 24h cadence");
        jcifs.CIFSContext guest=SmbClient.forLibrary("","");
        String testKey=UUID.randomUUID().toString();
        jcifs.CIFSContext one=SmbClient.forLibrary("qa\\reader",testKey);
        assert !guest.getCredentials().equals(one.getCredentials());
        for(int i=0;i<200;i++){
            jcifs.CIFSContext other=SmbClient.forLibrary("qa\\reader",testKey+i);
            assert guest.getTransportPool()==other.getTransportPool()&&one.getTransportPool()==other.getTransportPool();
            assert !one.getCredentials().equals(other.getCredentials());
        }
        assert one.getCredentials().equals(SmbClient.forLibrary("qa\\reader",testKey).getCredentials());
        System.out.println("PASS: one SMB transport pool, per-library credential isolation");
        String privateLabel="private-address/share/music-file";
        assert SmbIssue.of(new java.io.IOException(privateLabel,new java.net.SocketTimeoutException()))==SmbIssue.TIMEOUT;
        assert SmbIssue.of(new java.net.ConnectException(privateLabel))==SmbIssue.NETWORK;
        assert SmbIssue.of(new java.net.UnknownHostException(privateLabel))==SmbIssue.HOST;
        assert SmbIssue.of(new java.io.FileNotFoundException(privateLabel))==SmbIssue.MISSING;
        assert SmbIssue.of(new jcifs.smb.SmbException(jcifs.smb.NtStatus.NT_STATUS_ACCESS_DENIED,null))==SmbIssue.DENIED;
        assert SmbIssue.of(new jcifs.smb.SmbException(jcifs.smb.NtStatus.NT_STATUS_BAD_NETWORK_NAME,null))==SmbIssue.SHARE;
        for(SmbIssue problem:SmbIssue.values()){
            assert !problem.browse(false).contains(privateLabel)&&!problem.browse(true).contains(privateLabel);
            assert !problem.message(true,false).contains(privateLabel);
            assert !problem.message(false,true).contains(privateLabel);
        }
        assert !SmbIssue.TIMEOUT.message(false,true).equals(SmbIssue.TIMEOUT.message(true,false));
        System.out.println("PASS: fixed SMB error labels and timeout, address, share, permissions, file classification");
        Initials keys=new Initials();
        Song mp3=new Song("test","Music/mix.MP3");
        String bad=new String("测试歌曲".getBytes("GB18030"),StandardCharsets.ISO_8859_1);
        mp3.setTag(0,bad);mp3.setTag(1,"Björk");mp3.setTag(2,bad);
        assert mp3.repaired()&&!mp3.original()&&mp3.title.equals("测试歌曲");
        assert mp3.rawTag(0).equals(bad)&&mp3.rawTag(1).equals("Björk");
        String id=mp3.tagKey();
        mp3.original(true);
        assert mp3.title.equals(bad)&&mp3.album.equals(bad)&&mp3.artist.equals("Björk");
        Song copy=new Song("test",mp3.path);copy.copyTags(mp3);copy.original(false);
        assert id.equals(copy.tagKey())&&copy.title.equals("测试歌曲")&&copy.rawTag(2).equals(bad);
        assert !new Song("else",mp3.path).tagKey().equals(id);
        copy.setTag(0,"ok");copy.setTag(2,"album");assert !copy.repaired();
        Song cueMp3=new Song("test","a.mp3");cueMp3.cue=true;cueMp3.setTag(0,bad);
        assert cueMp3.title.equals(bad)&&!cueMp3.repaired();
        System.out.println("PASS: MP3 original labels, repaired display, per-library isolation, CUE unchanged");
        Song sample=new Song("local","Folder/Track01.flac");
        sample.artist="周杰倫";sample.album="我很忙";sample.title="青花瓷";
        keys.prepare(sample);
        for(String q:new String[]{"ZJL","z j l","Ｚｊｌ","Qhc","青花","qinghuaci","周杰","whm","Folder/Track"})
            assert keys.matches(sample,new Initials.Query(q)):q;
        assert !keys.matches(sample,new Initials.Query("zxy"));
        assert keys.matches(sample,new Initials.Query("Z"));
        assert keys.matches(sample,new Initials.Query("Q"));
        assert !keys.matches(sample,new Initials.Query("F"));
        assert !keys.matches(sample,new Initials.Query("!"));
        for(String[] pair:new String[][]{
            {"张学友","ZXY"},{"张學友","zxy"},{"蔡依林","cyl"},{"鄧麗君","DLJ"},
            {"重庆音乐会","cqyyh"},{"樂隊","yd"},{"单依纯","syc"},{"Jay Chou","JC"},
            {"Été à Noël","ean"},{"G.E.M. 邓紫棋","gemdzq"},{"星空 Live","XKL"}}){
            assert keys.get(pair[0]).matches(new Initials.Query(pair[1])):pair[0];
        }
        List<String> sorted=Arrays.asList("周杰伦","2026","《青花瓷》","Été","阿里山");
        sorted.sort(Comparator.comparing(s->keys.get(s).sort));
        assert sorted.equals(Arrays.asList("阿里山","Été","《青花瓷》","周杰伦","2026")):sorted;
        for(int i=0;i<5;i++)assert keys.get(sorted.get(i)).section==Initials.ABC.indexOf("aeqz#".charAt(i));
        System.out.println("PASS: offline initials, mixed scripts, pinyin, field search, A-Z sections");
        LyricMatch theme=new LyricMatch("故乡","歌手甲/制作组/录音室",284408);
        String full="故乡（《旅途》山海篇片尾曲）（Home）";
        assert theme.canRetry()&&theme.lead.equals("歌手甲")&&theme.base.equals("故乡");
        assert theme.score(full,"歌手甲",284,false)>=0;
        assert theme.score(full,"歌手甲",286,false)>=0;
        assert theme.score(full,"歌手甲",287,true)<0;
        assert theme.score(full,"歌手乙",284,true)<0;
        assert theme.score(full,"歌手甲/歌手乙",284,true)<0;
        assert theme.score("故乡人","歌手甲",284,false)<0;
        assert theme.score(full,"歌手甲",0,false)<0;
        for(String suffix:new String[]{" (Live)","（伴奏）"," (Remix)","（翻唱）","（Demo）","（现场版）"})
            assert theme.score(full+suffix,"歌手甲",284,true)<0;
        assert theme.score(full,"歌手甲",285,true)>theme.score(full,"歌手甲",284,false);
        LyricMatch tagged=new LyricMatch(full,"歌手甲",284000);
        assert tagged.canRetry()&&tagged.base.equals("故乡");
        assert tagged.score("故乡","歌手甲",284,true)>=0;
        assert tagged.score(full,"歌手甲",284,false)<tagged.score("故乡","歌手甲",286,true);
        assert tagged.score(full,"歌手甲",284,true)>tagged.score("故乡","歌手甲",284,true);
        LyricMatch alt=new LyricMatch("同樣","歌手甲",253991);
        assert alt.alternateGap("同样","歌手甲",273)==19;
        assert alt.alternateGap("同样","歌手乙",273)==0;
        assert alt.alternateGap("同样 (Live)","歌手甲",273)==0;
        assert alt.alternateGap("同样","歌手甲",258)==0;
        assert alt.alternateGap("同样","歌手甲",283)==0;
        assert !alt.fitsAlternate(Lrc.parse("plain"));
        assert !alt.fitsAlternate(Lrc.parse("[00:01]a\n[04:20]b"));
        Lrc timeline=Lrc.parse("[offset:300]\n[00:05]a\n[03:34]b");
        assert alt.fitsAlternate(timeline);
        long shift=timeline.align(1,182000,30000);
        assert shift==1700&&timeline.index(182000+30000+shift)==1;
        assert !LyricMatch.synchronizedText("[00:00.00]Intro\n[00:00.00]Other");
        assert !LyricMatch.synchronizedText("[00:00.00]\n[00:05.30]\nPlain text");
        assert LyricMatch.synchronizedText("[00:00.00]Intro\n[00:12.40]Verse");
        assert tagged.score(full,"歌手甲",289,true)<0;
        assert !new LyricMatch("普通歌曲","歌手甲",0).canRetry();
        assert new LyricMatch("故乡","歌手甲",0).score(full,"歌手甲",284,false)<0;
        assert LyricMatch.identity(full,"歌手甲",284,"a\r\nb").equals(LyricMatch.identity(full,"歌手甲",284,"a\nb "));
        assert !LyricMatch.identity(full,"歌手甲",284,"a").equals(LyricMatch.identity(full,"歌手甲",284,"b"));
        System.out.println("PASS: soundtrack credits, lead artist, duration, distinct versions and duplicate lyrics");
        Lrc l = Lrc.parse("[offset:+200]\n[00:02.30][00:04.300]Two\n[00:02.3]二\n[00:01.00]One");
        assert l.timed && l.lines.size()==3;
        assert l.index(799)==-1 && l.index(800)==0;
        assert l.index(2100)==1 && l.lines.get(1).text.equals("Two\n二");
        assert l.index(4100)==2 && l.index(1000)==0;
        assert !Lrc.parse("[ar:Artist]\nHello").timed;
        Lrc.Line w=Lrc.parse("[00:01.00]<00:01.00>A<00:02.00>B<00:03.00>C").lines.get(0);
        assert w.text.equals("ABC") && w.progress(1500,4000)==0.5f && w.progress(2200,4000)==1.2f;
        Lrc karaoke=Lrc.parse(Lrc.enhanced("[1000,1200](1000,400,0)春(1800,400,0)天\n[3000,500](3000,500,0)来"));
        Lrc.Line first=karaoke.lines.get(0);
        assert karaoke.words && first.text.equals("春天") && first.progress(1200,3000)==0.5f;
        assert first.progress(1600,3000)==1 && first.progress(2000,3000)==1.5f && first.progress(2400,3000)==2;
        assert Lrc.enhanced("[1000,500]invalid").isEmpty();
        assert Lrc.parse("[00:01]一二\n[00:02]三").lines.get(0).progress(1500,2000)==1;
        Lrc intro=Lrc.parse("[offset:+200]\n[00:06]甲\n[00:09]乙\n[00:19]丙");
        for(int t:new int[]{2799,2800,3800,4800,5799,5800,6500,15800,17800,18800,3800}){
            int dots=intro.countdown(intro.index(t),t);
            assert dots==(t==2800||t==15800?1:t==3800?2:t==4800||t==5799||t==17800?3:0);
        }
        assert !Lrc.parse("[00:04]短前奏").lines.get(0).leadIn;
        assert !Lrc.parse("纯文本").lines.get(0).leadIn;
        assert !Lrc.parse("[00:05]作曲：甲").lines.get(0).leadIn;
        assert !Lrc.parse("[00:01]<00:01>甲").lines.get(0).words;
        assert Lrc.parse("[00:01]<00:01>甲<00:03>\n[00:08]乙").countdown(0,5000)==1;
        assert Lrc.parse("[00:01]<00:01>甲<00:11>\n[00:12]乙").countdown(0,9000)==0;
        System.out.println("PASS: lead-in, offset, countdown boundaries, long notes, credits and rewind");
        String cue="PERFORMER \"Test\"\nTITLE \"Album\"\nFILE \"音乐.wav\" WAVE\n"+
            "TRACK 01 AUDIO\nTITLE \"First\"\nINDEX 01 00:00:00\n"+
            "TRACK 02 AUDIO\nTITLE \"Second\"\nINDEX 00 01:01:00\nINDEX 01 01:02:15\n";
        assert Song.decode(cue.getBytes(Charset.forName("GB18030"))).equals(cue);
        assert Song.decode(cue.getBytes(StandardCharsets.UTF_16)).equals(cue);
        for(String[] data:new String[][]{
            {"UTF-8","音乐测试"},{"UTF-16LE","音乐测试"},{"UTF-16BE","音樂測試"},
            {"GB18030","张学友的音乐"},{"Big5","張學友的音樂"},{"Shift_JIS","あの夏の空"},
            {"EUC-JP","あの夏の空"},{"EUC-KR","아름다운 음악"},{"windows-1252","Été à Noël"}}){
            String text=cue.replace("音乐",data[1]).replace("First",data[1]);
            String file=data[1]+".flac";
            CueText got=CueText.read(text.getBytes(data[0]),Collections.singletonList(file),null);
            assert got.text.equals(text):data[0]+" => "+got.encoding+" "+got.text;
            CueText forced=CueText.read(text.getBytes(data[0]),Collections.emptyList(),data[0]);
            assert forced.text.equals(text);
            String asciiFile=text.replace(data[1]+".wav","CD.wav");
            CueText auto=CueText.read(asciiFile.getBytes(data[0]),Collections.singletonList("CD.flac"),null);
            assert auto.text.equals(asciiFile):"ASCII FILE "+data[0]+" => "+auto.encoding+" "+auto.text;
        }
        for(String wrong:new String[]{"ISO-8859-1","GB18030"}){
            String original=cue.replace("First","你好");
            String broken=new String(original.getBytes(StandardCharsets.UTF_8),wrong);
            CueText fixed=CueText.read(broken.getBytes(StandardCharsets.UTF_8),Collections.singletonList("音乐.flac"),null);
            assert fixed.repaired && fixed.text.equals(original):wrong+" "+fixed.text;
        }
        System.out.println("PASS: encoding detection, manual selection and reversible repairs");
        List<String> files=Arrays.asList("音乐.flac");
        List<Song> tracks=Song.cue("A","Test/",files,cue);
        assert tracks.size()==2 && tracks.get(0).to==62200 && tracks.get(1).from==62200;
        assert tracks.get(1).title.equals("Second") && tracks.get(0).album.equals("Album");
        assert !tracks.get(0).key().equals(tracks.get(1).key());
        assert tracks.get(0).followedBy(tracks.get(1));
        String credits=cue.replace("INDEX 01 00:00:00","PERFORMER \"羅華 / 樂迷收藏\"\nINDEX 01 00:00:00");
        List<Song> marked=Song.cue("A","Test/",files,credits);
        assert marked.get(0).artist.equals("羅華")&&marked.get(1).artist.equals("Test");
        assert marked.get(0).key().equals(tracks.get(0).key());
        assert Song.cueArtist("甲/乙／乐迷珍藏").equals("甲/乙");
        assert Song.cueArtist("甲/乙").equals("甲/乙");
        assert Song.cueArtist("歌声收藏").equals("歌声收藏");
        assert Song.cueArtist("甲/收藏家").equals("甲/收藏家");
        LyricMatch folded=new LyricMatch("風與雲",marked.get(0).artist,marked.get(0).to-marked.get(0).from);
        assert folded.artist.equals("罗华")&&folded.title.equals("风与云");
        assert folded.score("风与云","罗华",62,true)==LyricMatch.EXACT+LyricMatch.SYNC;
        assert folded.score("風與雲","羅華",62,true)==folded.score("风与云","罗华",62,true);
        assert folded.score("风与云","罗华",70,true)<0;
        assert folded.score("风与云","歌手乙",62,true)<0;
        assert folded.score("风与云（現場）","罗华",62,true)<0;
        System.out.println("PASS: CUE performer cleanup, traditional credits, duration and version checks");
        Song other=new Song("B",tracks.get(1).path);other.cue=true;other.from=62200;
        assert !tracks.get(0).followedBy(other)&&!tracks.get(1).followedBy(tracks.get(0));
        for(int sr:new int[]{44100,48000,88200,96000,176400,192000}){
            long total=0;
            for(int f=0;f<75;f++){
                Song part=new Song("t","Album.flac");part.cue=true;
                part.from=Math.round(f*1000.0/75);part.to=Math.round((f+1)*1000.0/75);
                assert part.seekTicks(part.from)==f*40;
                assert part.seekTicks(part.from+127)==f*40+381;
                assert part.frameLimit(0,sr)==sr/75;
                total+=part.frameLimit(0,sr);
            }
            assert total==sr;
        }
        System.out.println("PASS: exact CUE frame times at six sample rates and adjacent track validation");
        assert Song.cue("A","",files,cue.replace("音乐.wav","../音乐.wav")).isEmpty();
        assert Song.cue("A","",files,cue.replace("01:02:15","99:72:77")).size()==1;
        Dop d=new Dop(2);
        ByteBuffer b=d.pack(ByteBuffer.wrap(new byte[]{1,2,3,4,5,6,7,8}),0,true,false);
        for(int n:new int[]{2,1,5,6,5,5,4,3,250,8,7,250})assert (b.get()&255)==n;
        assert !b.hasRemaining();
        d=new Dop(2);
        assert !d.pack(ByteBuffer.wrap(new byte[]{1,2}),0,false,true).hasRemaining();
        b=d.pack(ByteBuffer.wrap(new byte[]{4,8}),0,false,true);
        for(int n:new int[]{32,128,5,16,64,5})assert (b.get()&255)==n;
        System.out.println("PASS: LRC, enhanced timestamps, mixed encodings, CUE bounds, DoP packing");
    }
}
'''
with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp) / 'CoreTest.java'
    path.write_text(test, encoding='utf-8')
    dep = str(root / 'local/libs/*')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', dep, '-d', tmp, str(path),
                    *[str(root / 'src' / (x + '.java')) for x in ('Song', 'Discovery', 'Recording', 'SourceHealth', 'TagText', 'Lrc', 'VoiceNet', 'VoiceWeights', 'VoiceAlign', 'AiDisplay', 'LyricMatch', 'SourceFeed', 'Dop', 'CueText', 'Initials', 'Han', 'SmbIssue', 'SmbClient')]], check=True)
    subprocess.run(['java', '-ea', '-cp', tmp + os.pathsep + dep, 'net.lumadsd.tv.CoreTest'], check=True)
