package net.lumadsd.tv;

import java.util.*;
import java.util.regex.*;

/** A compact index over the current library. No file reads, network calls or audio analysis. */
final class Discovery {
    static final int ALL=0,LOCAL=1,SMB=2,ONLINE=3,GENRES=3;
    static final String[] SOURCES={"全部来源","本机","SMB","在线"};
    static final String[] TABS={"推荐","心情","场景","流派","语种","音质"};
    static final int LIMIT=30;

    enum Tile {
        POP("流行",4),ROCK("摇滚",14),CLASSIC("古典",12),JAZZ("爵士",7),ELECTRONIC("电子",1),
        RAP("说唱",2),RNB("R&B",5),FOLK("民谣",15),SCORE("影视游戏",6),ANIME("动漫音乐",8),
        CHINESE("国风",0),LIGHT("轻音乐",13),METAL("金属",14),BLUES("蓝调",15),COUNTRY("乡村",3),
        DANCE("舞曲",1),NEW_AGE("新世纪",5),INSTRUMENTAL("纯音乐",10),REGGAE("雷鬼",4),
        LATIN("拉丁",15),WORLD("世界音乐",13),SOUL("灵魂乐",2),PUNK("朋克",14),INDIE("独立",8),
        OPERA("歌剧",12),PIANO("钢琴",12),OTHER("其他流派",9),UNKNOWN("待分类",10),

        RELAX("舒缓",13),UPBEAT("活力",14),ROMANCE("浪漫",0),MELANCHOLY("伤感",5),
        DRIVE("开车听",3),KTV("KTV 欢唱",2),NIGHT("深夜放松",5),STUDY("专注时光",12),
        SPORT("运动健身",14),COFFEE("咖啡馆",7),
        MANDARIN("国语",4),CANTONESE("粤语",7),ENGLISH("英语",3),JAPANESE("日语",8),
        KOREAN("韩语",2),FRENCH("法语",15),GERMAN("德语",12),SPANISH("西班牙语",6),
        DSD("DSD 专区",9),SURROUND("多声道",11),HIRES("高解析",10),
        FLAC("FLAC",4),TAK("TAK",1),CUE("CUE 分轨",12),
        PERSONAL("猜你喜欢",0),RANDOM("随心听",1),FRESH("换个口味",13);

        final String label;
        final int art;
        final long bit;
        Tile(String label,int art){this.label=label;this.art=art;bit=1L<<ordinal();}
        boolean mix(){return ordinal()>=PERSONAL.ordinal();}
        boolean genre(){return ordinal()<=UNKNOWN.ordinal();}
    }
    private static final Tile[] KINDS=Tile.values();
    private static final Tile[][] SECTIONS={
        {Tile.PERSONAL,Tile.RANDOM,Tile.FRESH,Tile.KTV,Tile.DRIVE,Tile.NIGHT,
         Tile.SCORE,Tile.CANTONESE,Tile.ANIME,Tile.DSD,Tile.HIRES,Tile.SURROUND,
         Tile.CLASSIC,Tile.POP,Tile.ROCK,Tile.FOLK,Tile.JAZZ,Tile.ELECTRONIC,Tile.PIANO,Tile.LIGHT,
         Tile.FLAC,Tile.TAK,Tile.CUE},
        range(Tile.RELAX,Tile.MELANCHOLY),range(Tile.DRIVE,Tile.COFFEE),range(Tile.POP,Tile.UNKNOWN),
        range(Tile.MANDARIN,Tile.SPANISH),range(Tile.DSD,Tile.CUE)
    };
    private static Tile[] range(Tile first,Tile last){
        return Arrays.copyOfRange(KINDS,first.ordinal(),last.ordinal()+1);
    }
    static Tile[] genres(){return range(Tile.POP,Tile.PIANO);}
    private static long bits(Tile... kinds){
        long result=0;
        for(Tile t:kinds)result|=t.bit;
        return result;
    }
    private static final long GENRE_BITS=Tile.OTHER.bit-1;
    private static final long SOFT=bits(Tile.LIGHT,Tile.NEW_AGE,Tile.PIANO,Tile.RELAX);
    private static final long LIVELY=bits(Tile.ROCK,Tile.METAL,Tile.DANCE,Tile.PUNK,Tile.UPBEAT);
    private static final long ALBUM_HINTS=bits(Tile.SCORE,Tile.ANIME,Tile.KTV);
    private static final Map<String,Long> WORDS=new HashMap<>();
    private static final Map<String,Long> PHRASES=new LinkedHashMap<>();
    private static void names(Tile t,String names){
        for(String word:names.split("\\|")){
            Map<String,Long> map=word.matches("[a-z0-9&]+")?WORDS:PHRASES;
            map.put(word,map.getOrDefault(word,0L)|t.bit);
        }
    }
    static {
        names(Tile.POP,"pop|poprock|mandopop|cantopop|jpop|kpop|cpop|流行|華語流行");
        names(Tile.ROCK,"rock|rockabilly|poprock|hardrock|摇滚|搖滾");
        names(Tile.CLASSIC,"classical|symphony|symphonic|orchestral|baroque|concerto|古典|交响|交響|协奏曲|協奏曲");
        names(Tile.JAZZ,"jazz|bebop|爵士");
        names(Tile.ELECTRONIC,"electronic|electronica|edm|house|techno|trance|synthpop|dubstep|电音|電子|电子|電音");
        names(Tile.RAP,"rap|hiphop|hip hop|hip-hop|说唱|說唱|嘻哈");
        names(Tile.RNB,"r&b|rnb|r & b|rhythm and blues|节奏布鲁斯|節奏藍調");
        names(Tile.FOLK,"folk|folkrock|民谣|民謠");
        names(Tile.SCORE,"ost|soundtrack|soundtracks|sound track|游戏原声|影视原声|电影原声|原声带|原声音乐|原聲帶|原聲音樂|影視原聲|遊戲原聲|原声碟|サウンドトラック");
        names(Tile.ANIME,"anime|acg|acgn|anison|动漫|動漫|动画音乐|アニメ");
        names(Tile.CHINESE,"古风|古風|国风|國風|中国风|中國風|民乐|民樂|國樂");
        names(Tile.LIGHT,"easy listening|easylistening|lounge|轻音乐|輕音樂|轻音樂");
        names(Tile.METAL,"metal|heavy metal|金属|金屬");
        names(Tile.BLUES,"blues|蓝调|藍調|布鲁斯|布魯斯");
        names(Tile.COUNTRY,"country|bluegrass|乡村|鄉村");
        names(Tile.DANCE,"dance|disco|dancehall|edm|舞曲|迪斯科");
        names(Tile.NEW_AGE,"new age|new-age|newage|ambient|新世纪|新世紀|氛围音乐");
        names(Tile.INSTRUMENTAL,"instrumental|instrumentals|纯音乐|純音樂|器乐|器樂");
        names(Tile.REGGAE,"reggae|雷鬼");
        names(Tile.LATIN,"latin|salsa|拉丁");
        names(Tile.WORLD,"world music|worldbeat|世界音乐|世界音樂");
        names(Tile.SOUL,"soul|funk|灵魂乐|靈魂樂");
        names(Tile.PUNK,"punk|朋克");
        names(Tile.INDIE,"indie|alternative|另类|另類|独立音乐|獨立音樂");
        names(Tile.OPERA,"opera|歌剧|歌劇");
        names(Tile.PIANO,"piano|钢琴|鋼琴");
        names(Tile.RELAX,"calm|chill|chillout|relax|relaxing|lofi|lo-fi|放松|放鬆|舒缓|舒緩|治愈|療癒|助眠|冥想");
        names(Tile.UPBEAT,"upbeat|energetic|活力|欢快|歡快|动感");
        names(Tile.ROMANCE,"romance|romantic|love songs|浪漫|情歌|爱情|愛情");
        names(Tile.MELANCHOLY,"sad|melancholy|伤感|傷感|忧伤|憂傷");
        names(Tile.DRIVE,"driving|车载|車載|自驾|开车听");
        names(Tile.KTV,"ktv|karaoke|卡拉ok|卡拉ＯＫ|伴奏|欢唱");
        names(Tile.NIGHT,"sleep|sleeping|夜晚|助眠|睡眠|深夜");
        names(Tile.STUDY,"study|focus|专注|專注|学习音乐|工作音乐");
        names(Tile.SPORT,"workout|fitness|running|运动|運動|健身|跑步");
        names(Tile.MANDARIN,"mandarin|mandopop|国语|國語|普通话|普通話");
        names(Tile.CANTONESE,"cantonese|cantopop|粤语|粵語|广东话|廣東話");
        names(Tile.ENGLISH,"english|英语|英語|英文歌");
        names(Tile.JAPANESE,"japanese|日语|日語|日文歌|日本語");
        names(Tile.KOREAN,"korean|韩语|韓語|韩文歌");
        names(Tile.FRENCH,"french|法语|法語");
        names(Tile.GERMAN,"german|deutsch|德语|德語");
        names(Tile.SPANISH,"spanish|西班牙语|西班牙語");
    }
    private static final Pattern WORD=Pattern.compile("[a-z0-9]+(?:&[a-z]+)?");
    // Match whole Latin tokens. "Pop" in "popular" and "rap" in "photograph" are not tags.
    private static long classify(String raw){
        if(raw.isEmpty())return 0;
        String s=Initials.fold(raw).replace('_',' ').trim();
        long flags=0;
        Matcher words=WORD.matcher(s);
        while(words.find())flags|=WORDS.getOrDefault(words.group(),0L);
        for(Map.Entry<String,Long> phrase:PHRASES.entrySet()){
            if(s.contains(phrase.getKey()))flags|=phrase.getValue();
        }
        if(s.equals("原声")||s.equals("原聲"))flags|=Tile.SCORE.bit;
        if(s.equals("独立")||s.equals("獨立"))flags|=Tile.INDIE.bit;
        return flags;
    }

    private static long properties(Song song){
        String format=song.format();
        boolean dsd=format.equals("DSF")||format.equals("DFF")||format.equals("DSD");
        long flags=song.cue?Tile.CUE.bit:0;
        if(song.channels>2)flags|=Tile.SURROUND.bit;
        if(dsd)flags|=Tile.DSD.bit;
        else if(song.bitDepth>=24&&song.sampleRate>=88200)flags|=Tile.HIRES.bit;
        if(format.equals("FLAC"))flags|=Tile.FLAC.bit;
        if(format.equals("TAK"))flags|=Tile.TAK.bit;
        return flags;
    }
    private static long flags(Song song,boolean web,Map<String,Long> cache,String choice){
        String tag=song.genre.trim();
        long flags=cache.computeIfAbsent(tag,Discovery::classify);
        // Never feed opaque web paths or track titles into the classifier.
        long folder=web?0:cache.computeIfAbsent(song.dir(),Discovery::classify);
        long album=cache.computeIfAbsent(song.album,Discovery::classify)&ALBUM_HINTS;
        if((flags&GENRE_BITS)==0)flags|=folder|album;
        if((flags&GENRE_BITS)==0){
            boolean blank=tag.isEmpty()||tag.equalsIgnoreCase("unknown")||tag.equalsIgnoreCase("none")||tag.equals("未标注")||tag.equals("未知");
            flags|=blank?Tile.UNKNOWN.bit:Tile.OTHER.bit;
        }
        // Explicit language tags take precedence over folders, even in compilations.
        long languages=Tile.DSD.bit-Tile.MANDARIN.bit;
        if((flags&languages)==0)flags|=folder&languages;
        flags|=folder&(Tile.MANDARIN.bit-Tile.RELAX.bit);
        flags|=album;
        if(choice!=null){
            for(Tile kind:SECTIONS[GENRES])if(kind.name().equals(choice)&&(kind.bit&GENRE_BITS)!=0){
                flags=(flags&~(Tile.RELAX.bit-1))|kind.bit;
                break;
            }
        }
        if((flags&SOFT)!=0)flags|=Tile.RELAX.bit|Tile.NIGHT.bit|Tile.STUDY.bit;
        if((flags&LIVELY)!=0)flags|=Tile.UPBEAT.bit|Tile.SPORT.bit|Tile.DRIVE.bit;
        if((flags&(Tile.JAZZ.bit|Tile.FOLK.bit|Tile.LIGHT.bit))!=0)flags|=Tile.COFFEE.bit;
        if((flags&Tile.INSTRUMENTAL.bit)!=0)flags|=Tile.STUDY.bit;
        if((flags&Tile.POP.bit)!=0)flags|=Tile.DRIVE.bit;
        return flags|properties(song);
    }
    final List<Song> songs;
    final long[] masks;
    final int[][] counts=new int[SOURCES.length][KINDS.length];
    final int[] excludedCount=new int[SOURCES.length];
    final byte[] sources;
    final Map<String,String[]> credits;
    Discovery(List<Song> songs,Map<String,Integer> bySource,Map<String,String[]> credits){
        this(songs,bySource,credits,Collections.emptySet());
    }
    static boolean excluded(String[] artists,Set<String> blocked){
        if(artists==null||blocked.isEmpty())return false;
        for(String key:artists)if(blocked.contains(key))return true;
        return false;
    }
    Discovery(List<Song> songs,Map<String,Integer> bySource,Map<String,String[]> credits,Set<String> blocked){
        this(songs,bySource,credits,blocked,Collections.emptyMap());
    }
    Discovery(List<Song> songs,Map<String,Integer> bySource,Map<String,String[]> credits,Set<String> blocked,Map<String,String> choices){
        this.songs=songs;this.credits=credits;
        masks=new long[songs.size()];sources=new byte[songs.size()];
        Map<String,Long> cache=new HashMap<>();
        for(int i=0;i<songs.size();i++){
            Song s=songs.get(i);
            int src=bySource.getOrDefault(s.id,0);
            if(src==0)continue;
            if(excluded(credits.get(s.artist),blocked)){
                excludedCount[src]++;excludedCount[ALL]++;continue;
            }
            sources[i]=(byte)src;
            long mask=flags(s,src==ONLINE,cache,choices.isEmpty()?null:choices.get(s.key()));
            masks[i]=mask|Tile.PERSONAL.bit|Tile.RANDOM.bit|Tile.FRESH.bit;
            for(long rest=masks[i];rest!=0;rest&=rest-1){
                int tile=Long.numberOfTrailingZeros(rest);
                counts[src][tile]++;
                counts[ALL][tile]++;
            }
            if(cache.size()>8192)cache.clear();
        }
    }
    int size(int scope){return counts[scope][Tile.RANDOM.ordinal()];}
    List<Tile> tiles(int scope,int tab,boolean personal){
        ArrayList<Tile> result=new ArrayList<>();
        for(Tile t:SECTIONS[tab]){
            if(counts[scope][t.ordinal()]==0||!personal&&(t==Tile.PERSONAL||t==Tile.FRESH))continue;
            if(t==Tile.FRESH&&size(scope)<LIMIT*2)continue;
            result.add(t);
            if(tab==0&&result.size()==12)break;
        }
        return result;
    }
    boolean matches(int i,int scope,Tile t){
        return (scope==ALL||sources[i]==scope)&&(masks[i]&t.bit)!=0;
    }
    ArrayList<Song> group(int scope,Tile t){
        ArrayList<Song> result=new ArrayList<>(counts[scope][t.ordinal()]);
        for(int i=0;i<songs.size();i++)if(matches(i,scope,t))result.add(songs.get(i));
        return result;
    }

    static final class Mix {
        final ArrayList<Song> tracks=new ArrayList<>();
        final Map<String,String> reason=new HashMap<>();
    }
    static final class Profile {
        final Set<String> likes,artists;
        final Map<String,Integer> scores;
        final Map<String,Integer> recent=new HashMap<>();
        Profile(Set<String> likes,Set<String> artists,String[] recent,Map<String,Integer> scores){
            this.likes=likes;this.artists=artists;this.scores=scores;
            for(int i=0;i<recent.length;i++)this.recent.put(recent[i],i);
        }
        static Profile empty(){
            return new Profile(Collections.emptySet(),Collections.emptySet(),new String[0],Collections.emptyMap());
        }
    }
    private static final String[] NONE=new String[0];
    private String[] artists(Song s){return credits.getOrDefault(s.artist,NONE);}
    private static final class Taste {
        final Map<String,Integer> artists=new HashMap<>(),albums=new HashMap<>();
        final int[] genres=new int[KINDS.length];
        void add(Song s,long flags,String[] credits,int points){
            if(!s.album.isEmpty())albums.merge(s.album,points,Integer::sum);
            for(String name:credits)artists.merge(name,points,Integer::sum);
            for(long rest=flags&GENRE_BITS;rest!=0;rest&=rest-1)genres[Long.numberOfTrailingZeros(rest)]+=points;
        }
        int genre(long flags){
            int best=-1;
            for(long rest=flags&GENRE_BITS;rest!=0;rest&=rest-1){
                int bit=Long.numberOfTrailingZeros(rest);
                if(genres[bit]>(best<0?0:genres[best]))best=bit;
            }
            return best;
        }
        int artist(String[] credits){
            int best=0;
            for(String name:credits)best=Math.max(best,artists.getOrDefault(name,0));
            return best;
        }
        String reason(Song s,long mask,String[] credits,Profile p){
            for(String name:credits)if(p.artists.contains(name))return "收藏的歌手";
            if(p.likes.contains(s.key()))return "收藏回听";
            if(artist(credits)>0)return "常听歌手";
            if(albums.getOrDefault(s.album,0)>0)return "相似专辑";
            int g=genre(mask);
            if(g>=0)return "偏爱"+KINDS[g].label;
            return "探索曲库";
        }
    }
    private Taste learn(Profile p){
        Taste taste=new Taste();
        for(String name:p.artists)taste.artists.put(name,18);
        for(int i=0;i<songs.size();i++){
            if(sources[i]==0)continue;
            Song s=songs.get(i);
            String key=s.key();
            int feedback=p.scores.getOrDefault(key,0);
            int weight=(p.likes.contains(key)?12:0)+feedback*4;
            if(feedback==0&&p.recent.containsKey(key))weight+=p.recent.get(key)<20?3:1;
            if(weight!=0)taste.add(s,masks[i],artists(s),weight);
        }
        return taste;
    }
    // Avoid repeating a recording from another library without merging differently titled versions.
    private static boolean same(Song a,Song b){
        return !a.artist.isEmpty()&&!a.title.isEmpty()&&a.title.equalsIgnoreCase(b.title)&&a.artist.equalsIgnoreCase(b.artist);
    }
    Mix mix(int scope,Tile t,Profile profile,long seed,Mix previous,String playing){
        Mix mix=new Mix();
        Taste taste=t==Tile.RANDOM?new Taste():learn(profile);
        int n=songs.size();
        Random random=new Random(seed);
        float[] rank=new float[n],explore=new float[n];
        int[] repeats=new int[n];
        String[] lead=new String[n];
        Map<String,List<Song>> last=new HashMap<>();
        if(previous!=null)for(Song s:previous.tracks)last.computeIfAbsent(s.title,k->new ArrayList<>()).add(s);
        for(int i=0;i<n;i++){
            if(!matches(i,scope,t)){rank[i]=Float.NEGATIVE_INFINITY;continue;}
            Song s=songs.get(i);
            String key=s.key();
            String[] names=artists(s);
            lead[i]=names.length==0?"":names[0];
            float affinity=0,penalty=key.equals(playing)?500:0;
            if(t!=Tile.RANDOM){
                int genre=taste.genre(masks[i]);
                if(genre>=0)affinity+=Math.min(12,taste.genres[genre]);
                affinity+=Math.min(30,taste.artist(names));
                affinity+=Math.min(12,Math.max(0,taste.albums.getOrDefault(s.album,0)));
                if(profile.likes.contains(key))affinity+=9;
                int score=profile.scores.getOrDefault(key,0);
                if(score<0)penalty+=100;else affinity+=score*2;
                Integer recent=profile.recent.get(key);
                if(recent!=null)penalty+=recent<10?85:recent<30?35:10;
            }
            List<Song> prior=last.get(s.title);
            if(prior!=null)for(Song old:prior)if(old==s||old.key().equals(key)||same(old,s)){penalty+=300;break;}
            float noise=random.nextFloat()*18;
            rank[i]=affinity+noise-penalty;
            explore[i]=noise-affinity*.5f-penalty;
        }
        // Every fifth pick explores outside familiar artists. Re-score for variety after each choice.
        for(int k=0;k<LIMIT;k++){
            boolean fresh=t==Tile.FRESH||t==Tile.PERSONAL&&k%5==4;
            int best=-1;
            float top=Float.NEGATIVE_INFINITY;
            for(int i=0;i<n;i++){
                if(rank[i]==Float.NEGATIVE_INFINITY)continue;
                float score=(fresh?explore[i]:rank[i])-repeats[i];
                if(score>top){top=score;best=i;}
            }
            if(best<0)break;
            Song pick=songs.get(best);
            mix.tracks.add(pick);
            if(t==Tile.PERSONAL)mix.reason.put(pick.key(),fresh?"换个口味":taste.reason(pick,masks[best],artists(pick),profile));
            rank[best]=Float.NEGATIVE_INFINITY;
            for(int i=0;i<n;i++){
                if(rank[i]==Float.NEGATIVE_INFINITY)continue;
                Song s=songs.get(i);
                if(same(pick,s)){rank[i]=Float.NEGATIVE_INFINITY;continue;}
                boolean performer=!lead[best].isEmpty()&&lead[best].equals(lead[i]);
                boolean album=!pick.album.isEmpty()&&pick.album.equals(s.album);
                if(performer||album)repeats[i]=Math.min(90,repeats[i]+(performer?22:0)+(album?22:0));
            }
        }
        return mix;
    }
}
