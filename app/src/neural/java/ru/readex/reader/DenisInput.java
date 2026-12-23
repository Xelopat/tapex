package ru.readex.reader;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import ru.readex.reader.RussianSpeech.Phone;

/** Denis' trained IPA inventory and BOS/pad/EOS convention. No second phonemizer. */
final class DenisInput {
    private static final String LETTERS="абвгджзийклмнопрстуфхцчшщыэə";
    private static final int[] IDS={51,15,34,66,17,108,38,21,22,23,77,25,26,27,28,30,31,32,33,19,36,31,96,96,55,37,18,102};
    private final long[] buffer=new long[512];
    private int size=2;
    final List<Phone> words=new ArrayList<>();
    final List<Integer> positions=new ArrayList<>();

    private DenisInput(){buffer[0]=1;}

    private void emit(int id){
        buffer[size++]=id;
        buffer[size++]=0;
    }

    long[] ids(){
        buffer[size]=2;
        return Arrays.copyOf(buffer,size+1);
    }

    static List<DenisInput> split(String text){
        List<DenisInput> result=new ArrayList<>();
        DenisInput part=new DenisInput();
        Phone previous=null;
        boolean space=false;
        for(Phone p:RussianSpeech.plan(text,100)){
            if(p.sound==' '){
                if(p.punctuation!=0&&part.size>2){
                    part.emit(p.punctuation=='?'?13:p.punctuation=='!'?4:p.punctuation==','?8:10);
                    if(p.punctuation!=','||part.size>170){
                        result.add(part);
                        part=new DenisInput();
                    }
                }
                space=true;
                previous=null;
                continue;
            }
            // Bound the attention matrix even for a long URL or a string of digits.
            if(part.size>490||part.size>248&&(p.start>=0||space)){
                part.emit(8);
                result.add(part);
                part=new DenisInput();
            }
            if(part.size>2&&(p.start>=0||space))part.emit(3);
            space=false;
            if(p.start>=0){
                part.words.add(p);
                part.positions.add(part.size);
                previous=null;
            }
            if(p.accent&&!p.weak)part.emit(120);
            if(p.sound=='ц'||p.sound=='ч')part.emit(32);
            int id=IDS[LETTERS.indexOf(p.sound)];
            if(p.sound=='а'&&(!p.accent||p.weak))id=14;
            if(p.sound=='о'&&previous!=null&&previous.soft)id=85;
            if(p.sound=='и'&&(p.weak||previous!=null&&previous.vowel()))id=74;
            part.emit(id);
            // A single tap is often swallowed in the /tr/ cluster by this voice.
            if(p.sound=='р'&&previous!=null&&previous.sound=='т')part.emit(id);
            if(p.soft&&p.sound!='й'&&p.sound!='щ')part.emit(119);
            previous=p;
        }
        if(part.size>2){
            part.emit(10);
            result.add(part);
        }
        return result;
    }
}
