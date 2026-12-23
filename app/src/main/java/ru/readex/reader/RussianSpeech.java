package ru.readex.reader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small rule-based Russian front end. Offsets always refer to the original UTF-16 input. */
final class RussianSpeech {
    private static final Pattern TOKEN=Pattern.compile("[а-яёА-ЯЁ\\u0301]+|[0-9]+|[a-zA-Z]+|[,.!?…:;—–\\n]+");
    private static final String VOWELS="аоуыэияёюе";
    private static final String VOICED="бвгджз", UNVOICED="пфктшс";
    private static final String[] DIGITS="ноль один два три четыре пять шесть семь восемь девять".split(" ");
    private static final String[] LATIN=("эй би си ди и эф джи эйч ай джей кей эл эм эн о пи кью ар эс ти ю ви даблъю икс уай зэд").split(" ");
    private static final Map<String,Integer> STRESS=new HashMap<>();
    static {
        String words="одИн четЫре вОсемь дЕвять дАблъю Утром рекОй поднялсЯ тумАн сОнце мЕдленно освещАло "+
            "дАльний бЕрег молокО водА вОду окнО Окна землЯ землЕ нЕбо привЕт читАть читАет читАю "+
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
        final int ms;
        int start=-1,end;
        double tone;
        Phone(char sound,boolean soft,boolean accent,int ms){
            this.sound=sound;
            this.soft=soft;
            this.accent=accent;
            this.ms=ms;
        }
        boolean vowel(){return VOWELS.indexOf(sound)>=0;}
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
                tune(phrase,token.contains("?"));
                add(' ',false,false,token.matches(".*[.!?…].*")?260:140);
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
            }
        }
        tune(phrase,false);
        if(phones.isEmpty()||phones.get(phones.size()-1).sound!=' ')add(' ',false,false,65);
        return phones;
    }

    // Phrase declination with a rise on the final accent of a question.
    private void tune(int from,boolean question){
        int end=phones.size(),last=end-1;
        while(last>from&&!phones.get(last).accent)last--;
        for(int i=from;i<end;i++){
            Phone p=phones.get(i);
            double t=(i-from+1.0)/(end-from);
            p.tone=132-23*t+(p.accent?12:0)+(question&&i>=last?32:0);
        }
    }

    private void word(String input){
        int stress=input.indexOf('\u0301')-1;
        String word=input.replace("\u0301","");
        if(word.equals("что"))word="што";
        if(word.equals("солнце"))word="сонце";
        if(stress<0)stress=word.indexOf('ё');
        if(stress<0)stress=STRESS.getOrDefault(word,-1);
        if(stress<0){
            int last=-1;
            for(int i=0;i<word.length();i++)if(VOWELS.indexOf(word.charAt(i))>=0){
                stress=last;
                last=i;
            }
            if(stress<0)stress=last;
        }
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
                if(i!=stress){
                    if(c=='о')c='а';
                    if(glide>=0&&glide!=2)c=hard?'ы':'и';
                }
                add(c,false,i==stress,i==stress?142:79);
                continue;
            }
            if(c==next)continue;
            boolean soft="йчщ".indexOf(c)>=0||("еёиюяь".indexOf(next)>=0&&"жшц".indexOf(c)<0);
            int voiced=VOICED.indexOf(c),unvoiced=UNVOICED.indexOf(c);
            if(voiced>=0&&!word.equals("в")&&(" пфктшсхчщц".indexOf(next)>=0||next=='ь'&&i+2==word.length()))
                c=UNVOICED.charAt(voiced);
            else if(unvoiced>=0&&"бгджз".indexOf(next)>=0)c=VOICED.charAt(unvoiced);
            add(c,soft,false,"сзшжфвхцчщ".indexOf(c)>=0?102:c=='р'?62:76);
        }
    }
}
