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
    private static final Pattern WEAK=Pattern.compile("в|к|из|на|под|от|за|по|для|о|об|у|до|со|во|над|без|не|ни|ли|же|бы|и|а|да|что");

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
        int start=-1,end;
        boolean weak;
        char punctuation;
        Phone(char sound,boolean soft,boolean accent){
            this.sound=sound;
            this.soft=soft;
            this.accent=accent;
        }
        boolean vowel(){return VOWELS.indexOf(sound)>=0||sound=='ə';}
    }

    private final List<Phone> phones=new ArrayList<>();
    static List<Phone> plan(String text){
        return new RussianSpeech().parse(text);
    }

    private void add(char sound,boolean soft,boolean accent){
        phones.add(new Phone(sound,soft,accent));
    }

    private List<Phone> parse(String text){
        Matcher matcher=TOKEN.matcher(text);
        Matcher ahead=TOKEN.matcher(text);
        String previous="";
        while(matcher.find()){
            String token=matcher.group().toLowerCase(Locale.ROOT);
            char first=token.charAt(0);
            if(!Character.isLetterOrDigit(first)&&first!='\u0301'){
                add(' ',false,false);
                phones.get(phones.size()-1).punctuation=token.contains("?")?'?':token.contains("!")?'!':
                    token.matches(".*[.…].*")?'.':',';
                previous="";
                continue;
            }
            int index=phones.size();
            if((first>='0'&&first<='9')||(first>='a'&&first<='z')){
                for(int i=0;i<token.length();i++){
                    char c=token.charAt(i);
                    word(c<='9'?DIGITS[c-'0']:LATIN[c-'a'],-1);
                    if(i+1<token.length())add(' ',false,false);
                }
            }else{
                String next=ahead.find(matcher.end())?ahead.group().toLowerCase(Locale.ROOT):"";
                word(token,contextStress(previous,token,next));
            }
            previous=token;
            if(index<phones.size()){
                Phone head=phones.get(index);
                head.start=matcher.start();
                head.end=matcher.end();
            }
        }
        return phones;
    }

    // Only override the dictionary when a neighbouring word is a strong cue.
    // Punctuation ends the context. Explicit accents always win.
    private static int contextStress(String left,String word,String right){
        switch(word){
            case "замок":
                if(left.matches("дверной|навесной|кодовый|зажигания|врезной|амбарный|отпереть|запереть|вскрыть|открыл|отпер|открыть|сменить")
                    ||right.matches("двери|зажигания|щёлкнул|щелкнул|заклинило|сломался"))return 3;
                if(left.matches("рыцарский|древний|средневековый|старинный|королевский|огромный")
                    ||right.matches("короля|князя|графа|возвышался"))return 1;
                break;
            case "стоит":
                if(left.matches("сколько|чего|недорого")||right.matches("дорого|дёшево|дешево|денег|рубль|попробовать|подумать"))return 2;
                if(right.matches("возле|рядом|посреди|напротив|неподвижно"))return 3;
                break;
            case "плачу":
                if(right.matches("деньги|наличными|картой|налоги|аренду|за"))return 4;
                if(right.matches("от|навзрыд|часто")||left.equals("горько"))return 2;
                break;
            case "мука":
                if(left.matches("пшеничная|ржаная|овсяная|кукурузная|рисовая")||right.equals("высшего"))return 3;
                if(left.matches("сущая|настоящая|страшная|невыносимая"))return 1;
                break;
            case "дорога":
                if(left.matches("мне|ему|ей|нам|тебе|очень|так|слишком"))return 5;
                if(right.matches("домой|вела|шла|петляла|лежала"))return 3;
                break;
            case "горы":
                if(left.matches("вершине|вершины|подножия|вершину|склоне|склона|подножье"))return 3;
                break;
            case "уже":
                if(right.matches("прежнего|обычного|плеч|талии")||left.matches("гораздо|намного|чуть"))return 0;
                return 2;
        }
        return -1;
    }

    private void word(String input,int context){
        int stress=input.indexOf('\u0301')-1;
        if(stress<0)stress=context;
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
                    if(i==0||VOWELS.indexOf(prev)>=0||prev=='ь'||prev=='ъ')add('й',true,false);
                    c="аоуэ".charAt(glide);
                }
                boolean hard="шжц".indexOf(prev)>=0;
                if(hard&&c=='и')c='ы';
                boolean strong=i==stress&&!weak;
                if(!strong){
                    if(c=='о')c='ə';
                    if(c=='а'&&i!=pre&&i!=0&&i!=word.length()-1&&!weak)c='ə';
                    if(glide==3)c=hard?'ы':'и';
                    if(glide==0&&i<stress)c=hard?'ы':'и';
                }
                add(c,false,i==stress);
                continue;
            }
            if(c==next&&c!='н')continue;
            boolean soft="йчщ".indexOf(c)>=0||("еёиюяь".indexOf(next)>=0&&"жшц".indexOf(c)<0);
            int voiced=VOICED.indexOf(c),unvoiced=UNVOICED.indexOf(c);
            if(voiced>=0&&("пфктшсхчщц".indexOf(next)>=0||!weak&&(next==' '||next=='ь'&&i+2==word.length())))
                c=UNVOICED.charAt(voiced);
            else if(unvoiced>=0&&"бгджз".indexOf(next)>=0)c=VOICED.charAt(unvoiced);
            add(c,soft,false);
        }
        for(int i=start;i<phones.size();i++)phones.get(i).weak=weak;
    }
}
