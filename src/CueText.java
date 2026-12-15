package net.lumadsd.tv;

import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import org.mozilla.universalchardet.UniversalDetector;

/** Decode sidecars without changing the original bytes. Files in the folder are independent evidence. */
final class CueText {
    static final String[] CHOICES={"自动识别并修复","UTF-8","GB18030","Big5","Shift_JIS","EUC-JP","EUC-KR",
        "UTF-16LE","UTF-16BE","windows-1252","windows-1251","ISO-8859-1"};
    static final Pattern FILE=Pattern.compile("(?im)^\\s*FILE[ \\t]+(?:\"([^\"\\r\\n]+)\"|([^\\r\\n]+?))[ \\t]+\\S+[ \\t]*$");
    static final String COMMON="的一是不了人在有我他这为之来个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没从本情很最重力把机但长开手明月光海山花乐爱音乐歌曲风雨夜星空水梦想世界再永远思念泪相遇城故事春夏秋冬美晚安张王陈林周黄邓丽君杰伦红蓝黑白色声音落雪路归故乡等留时间边甜蜜忘记朋友岁回忆无尽深处专辑试听试测试演唱会向你我他她";
    static final String TRAD="這為來個們說國時於會後對著裡過發無經當與學進種將還見從沒長開樂愛風夢遠淚張陳黃鄧麗傑倫紅藍聲歸鄉間記歲憶盡處專輯試聽邊雲燈";
    final String text,encoding;
    final boolean repaired;
    CueText(String s,String enc,boolean fixed){text=s;encoding=enc;repaired=fixed;}
    static String key(String id,String path){
        return "cue."+UUID.nameUUIDFromBytes((id+"\n"+path).getBytes(StandardCharsets.UTF_8));
    }
    static String decode(byte[] bytes,String name){
        try{
            String s=Charset.forName(name).newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return s.startsWith("\ufeff")?s.substring(1):s;
        }catch(CharacterCodingException|IllegalArgumentException ex){return null;}
    }
    static String wide(byte[] b){
        if(b.length<4)return null;
        if(b[0]==-1&&b[1]==-2)return b[2]==0&&b[3]==0?"UTF-32LE":"UTF-16LE";
        if(b[0]==-2&&b[1]==-1)return "UTF-16BE";
        if(b[0]==0&&b[1]==0&&b[2]==-2&&b[3]==-1)return "UTF-32BE";
        int n=Math.min(512,b.length)/2,even=0,odd=0;
        for(int i=0;i<n;i++){if(b[2*i]==0)even++;if(b[2*i+1]==0)odd++;}
        if(odd>n/3&&even<n/8)return "UTF-16LE";
        if(even>n/3&&odd<n/8)return "UTF-16BE";
        return null;
    }
    static int quality(String s){
        int score=0,han=0,latin=0,kana=0,hangul=0;
        for(int i=0;i<Math.min(s.length(),16384);i++){
            char c=s.charAt(i);
            if(c=='\u0000'||c=='\ufffd'||(c>=128&&c<160)||Character.getType(c)==Character.PRIVATE_USE)score-=18;
            else if(c>=0x4e00&&c<=0x9fff){
                han++;
                if(COMMON.indexOf(c)>=0||TRAD.indexOf(c)>=0)score+=4;
                if("锟斤拷鈥鏂鐨浣鍥绔缁绾涓杩銆".indexOf(c)>=0)score-=3;
            }else if(c>=0x3040&&c<=0x30ff)kana++;
            else if(c>=0xac00&&c<=0xd7a3)hangul++;
            else if(c>=0xff61&&c<=0xff9f)score-=2;
            else if(c>=0xc0&&c<0x250)latin++;
        }
        if(kana>=2)score+=Math.min(32,kana*3);
        if(hangul>=2)score+=Math.min(24,hangul*2);
        if(latin>=4&&latin>han*2)score-=Math.min(36,latin);
        return score;
    }
    static int files(String text,Set<String> names){
        if(names.isEmpty())return 0;
        int n=0;
        Matcher f=FILE.matcher(text);
        while(f.find()){
            String name=f.group(1)==null?f.group(2):f.group(1);
            if(names.contains(name))n+=2;
            else if(names.contains(Song.stem(name)))n++;
        }
        return n;
    }
    static String repair(String line,Set<String> names){
        if(line.length()>8192||line.chars().allMatch(c->c<128))return line;
        int score=quality(line),hits=files(line,names);
        String best=line;
        for(String wrong:new String[]{"windows-1252","ISO-8859-1","GB18030","Big5","Shift_JIS"}){
            try{
                Charset cs=Charset.forName(wrong);
                ByteBuffer b=cs.newEncoder().encode(CharBuffer.wrap(line));
                String fixed=StandardCharsets.UTF_8.newDecoder().decode(b).toString();
                if(fixed.equals(line)||!line.equals(new String(fixed.getBytes(StandardCharsets.UTF_8),cs)))continue;
                int value=quality(fixed),matched=files(fixed,names);
                boolean telltale=line.matches(".*(?:Ã.|Â.|â€|æ.|ç.|ðŸ|[\\u0080-\\u009f]).*");
                if(matched>hits||(matched==hits&&(value>=score+4||(telltale&&value>=score)))){
                    best=fixed;score=value;hits=matched;
                }
            }catch(IllegalArgumentException|CharacterCodingException ignored){}
        }
        return best;
    }
    static CueText automatic(String s,String encoding,Set<String> names){
        StringBuilder out=new StringBuilder();boolean changed=false;
        for(String line:s.split("\n",-1)){
            String fixed=repair(line,names);
            if(!line.equals(fixed))changed=true;
            out.append(fixed).append('\n');
        }
        return new CueText(changed?out.substring(0,out.length()-1):s,encoding,changed);
    }
    static CueText read(byte[] b,List<String> files,String override){
        if(override!=null&&!override.isEmpty()){
            String raw=decode(b,override);
            if(raw==null)throw new IllegalArgumentException("文件不符合所选编码");
            return new CueText(raw,override,false);
        }
        Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(String file:files){names.add(file);names.add(Song.stem(file));}
        String wide=wide(b);
        String first=wide!=null?wide:"UTF-8";
        String s=decode(b,first);
        if(s!=null)return automatic(s,first,names);
        UniversalDetector detector=new UniversalDetector();
        detector.handleData(b,0,Math.min(b.length,131072));detector.dataEnd();
        String guess=detector.getDetectedCharset();
        if("GB2312".equalsIgnoreCase(guess)||"GBK".equalsIgnoreCase(guess))guess="GB18030";
        Set<String> candidates=new LinkedHashSet<>();
        if(guess!=null)candidates.add(guess);
        Collections.addAll(candidates,"GB18030","Big5","Shift_JIS","EUC-JP","EUC-KR","windows-1252","windows-1251","ISO-8859-1");
        int score=Integer.MIN_VALUE,hits=-1;String selected=null;
        for(String enc:candidates){
            String sample=decode(b,enc);
            if(sample==null)continue;
            int matched=files(sample,names);
            int value=quality(sample)+(enc.equalsIgnoreCase(guess)?14:enc.equals("GB18030")?3:0);
            if(matched>hits||(matched==hits&&value>score)){
                selected=enc;s=sample;score=value;hits=matched;
            }
        }
        return automatic(s,selected,names);
    }
}
