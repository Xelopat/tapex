package ru.readex.reader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small rule-based Russian front end. Offsets always refer to the original UTF-16 input. */
final class RussianSpeech {
    private static final Pattern TOKEN=Pattern.compile("[а-яёА-ЯЁ\\u0301]+|[0-9]+|[a-zA-Z]+|[,.!?…:;—–\\n]+");
    private static final String VOWELS="аоуыэияёюе";
    private static final String VOICED="бвгджз", UNVOICED="пфктшс";
    private static final String[] DIGITS="ноль один два три четыре пять шесть семь восемь девять".split(" ");
    private static final String[] LATIN=("эй би си ди и эф джи эйч ай джей кей эл эм эн о пи кью ар эс ти ю ви даблъю икс уай зэд").split(" ");
    private static final Pattern WEAK=Pattern.compile("в|к|из|на|под|от|за|по|для|о|об|у|до|со|во|над|без|не|ни|ли|же|бы|и|а|но|да|что");

    private static final Map<String,Integer> STRESS=new HashMap<>();
    static {
        String words="лОгина лОгин парОля одИн четЫре вОсемь дЕвять дАблъю Утром рекОй поднЯлся тумАн сОнце мЕдленно освещАло "+
            "сОлнце дАльний бЕрег молокО водА вОду окнО Окна землЯ землЕ нЕбо привЕт читАть читАет читАю "+
            "читАем кнИга кнИгу кнИги странИца стрАнный говорИт говорИть тепЕрь своЕй своЕго ещЁ сейчАс "+
            "сегОдня вчерА всегдА когдА тогдА потомУ тогО егО менЯ тебЯ себЯ еЁ емУ одномУ однА однО онА онИ "+
            "онО былА бЫло бЫли бУдет котОрый котОрая человЕк людЕй врЕмя вОздух хорошО большОй красИво "+
            "тишинА ночнОй темнО далекО дорОга головА голосА закАт красОта окнОм стоИт летИт делА";
        for(String word:words.split(" ")){
            for(int i=0;i<word.length();i++)if(Character.isUpperCase(word.charAt(i)))
                STRESS.put(word.toLowerCase(Locale.ROOT),i);
        }
    }

    static final class Phone {
        final char sound;
        final boolean soft,accent;
        int ms;
        int start=-1,end;
        double tone,endTone;
        boolean weak;
        char punctuation;
        Phone(char sound,boolean soft,boolean accent,int ms){
            this.sound=sound;
            this.soft=soft;
            this.accent=accent;
            this.ms=ms;
        }
        boolean vowel(){return VOWELS.indexOf(sound)>=0||sound=='ə';}
    }

    private final List<Phone> phones=new ArrayList<>();
    private final double rate;

    static List<Phone> plan(String text,int speed){
        return new RussianSpeech(speed).parse(text);
    }

    private RussianSpeech(int speed){rate=Math.max(50,Math.min(300,speed))/100.0;}

    private void add(char sound,boolean soft,boolean accent,int ms){
        phones.add(new Phone(sound,soft,accent,(int)Math.round(ms/rate)));
    }

    private List<Phone> parse(String text){
        Matcher matcher=TOKEN.matcher(text);
        int phrase=0;
        while(matcher.find()){
            String token=matcher.group().toLowerCase(Locale.ROOT);
            char first=token.charAt(0);
            if(!Character.isLetterOrDigit(first)&&first!='\u0301'){
                tune(phrase,token.contains("?")?'?':token.matches(".*[.!…].*")?'.':',');
                add(' ',false,false,token.matches(".*[.!?…].*")?260:140);
                phones.get(phones.size()-1).punctuation=token.contains("?")?'?':token.contains("!")?'!':
                    token.matches(".*[.…].*")?'.':',';
                phrase=phones.size();
                continue;
            }
            int index=phones.size();
            if((first>='0'&&first<='9')||(first>='a'&&first<='z')){
                for(int i=0;i<token.length();i++){
                    char c=token.charAt(i);
                    word(c<='9'?DIGITS[c-'0']:LATIN[c-'a']);
                    if(i+1<token.length())add(' ',false,false,38);
                }
            }else word(token);
            if(index<phones.size()){
                Phone head=phones.get(index);
                head.start=matcher.start();
                head.end=matcher.end();
                if(!head.weak&&matcher.end()<text.length()&&Character.isSpaceChar(text.charAt(matcher.end())))
                    add(' ',false,false,36);
            }
        }
        tune(phrase,'.');
        if(phones.isEmpty()||phones.get(phones.size()-1).sound!=' ')add(' ',false,false,65);
        return phones;
    }

    // Group short function words with their neighbours. A pitch gesture spans the
    // onset and nucleus of a syllable, instead of restarting on every phone.
    private void tune(int from,char ending){
        int end=phones.size(),last=-1;
        for(int i=from;i<end;i++){
            Phone p=phones.get(i);
            if(p.accent&&!p.weak)last=i;
        }
        double hz=120;
        for(int i=from;i<end;i++){
            Phone p=phones.get(i);
            Phone next=i+1<end?phones.get(i+1):null;
            double pos=(i-from+1.0)/(end-from);
            double base=122-20*pos+4*Math.sin(pos*8);
            boolean lead=next!=null&&next.accent&&!next.weak;
            p.tone=hz;
            if(i==last){
                hz=ending=='?'?164:ending==','?132:94;
                p.ms=Math.round(p.ms*1.17f);
            }else if(last>=0&&i>last){
                hz=ending=='?'?130:ending==','?124:91;
                if(p.vowel())p.ms=Math.round(p.ms*1.19f);
            }else if(p.accent&&!p.weak)hz=base+12+5*Math.sin(i*1.8);
            else hz=base+(lead?7:0);
            p.endTone=hz;
            if(next!=null&&!next.vowel()&&!p.vowel()&&next.sound!=' '&&p.sound!=' ')
                p.ms=Math.round(p.ms*.83f);
        }
    }

    private void word(String input){
        int stress=input.indexOf('\u0301')-1;
        String word=input.replace("\u0301","");
        boolean weak=stress<0&&WEAK.matcher(word).matches();
        if(stress<0)stress=word.indexOf('ё');
        if(stress<0)stress=STRESS.getOrDefault(word,-1);
        if(stress<0){
            int code=RussianStress.lookup(word);
            int remaining=code==0?2:code&127;
            for(int i=word.length()-1;i>=0;i--)if(VOWELS.indexOf(word.charAt(i))>=0){
                stress=i;
                if(--remaining==0)break;
            }
            if((code&128)!=0)word=word.substring(0,stress)+"ё"+word.substring(stress+1);
        }
        int start=phones.size();
        if(word.equals("что"))word="што";
        if(word.equals("солнце"))word="сонце";
        if(word.equals("чтобы"))word="штобы";
        if(word.equals("сердце"))word="серце";
        if(word.equals("его"))word="ево";
        if(word.equals("мягкий"))word="мяхкий";
        if(word.endsWith("тся")||word.endsWith("ться"))word=word.substring(0,word.lastIndexOf('т'))+"ца";
        int pre=-1;
        for(int i=0;i<stress;i++)if(VOWELS.indexOf(word.charAt(i))>=0)pre=i;
        for(int i=0;i<word.length();i++){
            char c=word.charAt(i),prev=i==0?' ':word.charAt(i-1);
            char next=i+1<word.length()?word.charAt(i+1):' ';
            if(c=='г'&&(word.equals("сегодня")||i==word.length()-2&&
                    (word.endsWith("ого")||word.endsWith("его"))&&!word.equals("много")&&!word.equals("строго")))
                c='в';
            if(c=='ь'||c=='ъ')continue;
            if(VOWELS.indexOf(c)>=0){
                int glide="яёюе".indexOf(c);
                if(glide>=0){
                    if(i==0||VOWELS.indexOf(prev)>=0||prev=='ь'||prev=='ъ')add('й',true,false,54);
                    c="аоуэ".charAt(glide);
                }
                boolean hard="шжц".indexOf(prev)>=0;
                if(hard&&c=='и')c='ы';
                boolean strong=i==stress&&!weak;
                if(!strong){
                    if(c=='о'||c=='а')c=i==pre||i==0||weak?'а':'ə';
                    if(glide==3)c=hard?'ы':'и';
                    if(glide==0&&i<stress)c=hard?'ы':'и';
                }
                add(c,false,i==stress,strong?133:i==pre?86:72);
                continue;
            }
            if(c==next)continue;
            boolean soft="йчщ".indexOf(c)>=0||("еёиюяь".indexOf(next)>=0&&"жшц".indexOf(c)<0);
            int voiced=VOICED.indexOf(c),unvoiced=UNVOICED.indexOf(c);
            if(voiced>=0&&("пфктшсхчщц".indexOf(next)>=0||!weak&&(next==' '||next=='ь'&&i+2==word.length())))
                c=UNVOICED.charAt(voiced);
            else if(unvoiced>=0&&"бгджз".indexOf(next)>=0)c=VOICED.charAt(unvoiced);
            int ms="сшфх".indexOf(c)>=0?96:"жзв".indexOf(c)>=0?77:
                "цчщ".indexOf(c)>=0?114:c=='р'?70:c=='й'?49:"мнл".indexOf(c)>=0?79:81;
            add(c,soft,false,ms);
        }
        for(int i=start;i<phones.size();i++)phones.get(i).weak=weak;
    }
}
