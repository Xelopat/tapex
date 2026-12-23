package ru.readex.reader;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.List;

import ru.readex.reader.RussianSpeech.Phone;

/** Offline source-filter voice. Gestures update at 1 kHz, resonators at the PCM rate. */
final class ArticulatoryVoice {
    static final int HZ=16000;
    private static final int SAMPLES=HZ/1000;

    // Normalized articulator positions. These are perceptual tuning parameters, not measurements.
    private static final class Target {
        final double jaw,front,round;
        Target(double jaw,double front,double round){
            this.jaw=jaw;
            this.front=front;
            this.round=round;
        }
    }

    private static Target target(Phone p){
        switch(p.sound){
            case 'а':return new Target(.93,.27,0);
            case 'ə':return new Target(.43,.39,0);
            case 'о':return new Target(.52,.09,.86);
            case 'у':return new Target(.09,.04,1);
            case 'ы':return new Target(.18,.37,0);
            case 'и':return new Target(.05,.91,0);
            case 'э':return new Target(.40,.66,0);
            case 'й':return new Target(.02,1,0);
            case 'ш':case 'ж':return new Target(.21,.32,.5);
            case 'ч':case 'щ':return new Target(.15,.89,.26);
            case 'л':return new Target(.19,p.soft?.87:.05,.1);
            case 'р':return new Target(.32,p.soft?.76:.43,0);
            case 'т':case 'д':case 'н':return new Target(.055,p.soft?.95:.53,0);
            case 'п':case 'б':case 'м':case 'ф':case 'в':
                return new Target(.21,p.soft?.89:.13,.18);
            case 'к':case 'г':case 'х':return new Target(.11,p.soft?.9:.66,0);
            default:return new Target(.17,p.soft?.94:.52,0);
        }
    }

    // Unit-mass critically damped spring, semi-implicit Euler with a 1 ms step.
    private static final class Muscle {
        double x,v;
        final double omega;
        Muscle(double rest,double omega){x=rest;this.omega=omega;}
        double move(double goal){
            v+=omega*omega*(goal-x)-2*omega*v;
            return x+=v;
        }
    }

    private final Muscle jaw=new Muscle(.25,.078),tongue=new Muscle(.4,.103),
        lips=new Muscle(0,.085),velum=new Muscle(0,.16),touch=new Muscle(0,.38);
    private final Resonator first=new Resonator(),second=new Resonator(),third=new Resonator(),
        fourth=new Resonator(),nasal=new Resonator(),hiss=new Resonator(),
        sibilant=new Resonator(),fifth=new Resonator(),sixth=new Resonator(),
        seventh=new Resonator(),eighth=new Resonator();
    private double phase,flow,previous,dc,voice,noise,pitch=125;
    private double jitter,shimmer=1,openPhase=.62,aspiration;
    private int random=718291;

    // Damped resonators. Preserve filter history when the tract changes shape.
    private static final class Resonator {
        double a,b,g,y1,y2;
        void tune(double hz,double bandwidth){
            double r=Math.exp(-Math.PI*bandwidth/HZ);
            double angle=2*Math.PI*hz/HZ;
            a=2*r*Math.cos(angle);
            b=r*r;
            g=1-a+b;
        }
        double tick(double input){
            double y=g*input+a*y1-b*y2;
            y2=y1;
            return y1=y;
        }
    }

    static SpeechTiming render(String text,int rate,int pitchPercent,File output) throws IOException {
        List<Phone> phones=RussianSpeech.plan(text,rate);
        int frames=0;
        SpeechTiming timing=new SpeechTiming();
        timing.sampleRate(HZ);
        for(Phone p:phones){
            if(p.start>=0)timing.add(p.start,p.end,frames);
            frames+=p.ms*SAMPLES;
        }
        ArticulatoryVoice synth=new ArticulatoryVoice();
        try(OutputStream out=new BufferedOutputStream(new FileOutputStream(output))){
            header(out,frames*2,HZ);
            synth.speak(out,phones,Math.max(50,Math.min(200,pitchPercent))/100.0);
        }
        return timing;
    }

    private void speak(OutputStream out,List<Phone> phones,double pitchScale) throws IOException {
        pitch=125*pitchScale;
        nasal.tune(265,95);
        fifth.tune(4300,300);
        sixth.tune(5400,400);
        seventh.tune(6400,500);
        eighth.tune(7400,600);
        Target[] goals=new Target[phones.size()];
        for(int i=0;i<goals.length;i++)goals[i]=target(phones.get(i));
        byte[] pcm=new byte[SAMPLES*2];
        for(int i=0;i<phones.size();i++){
            Phone p=phones.get(i);
            Target here=goals[i];
            boolean linked=p.sound!=' '&&i+1<goals.length&&phones.get(i+1).sound!=' ';
            Target next=linked?goals[i+1]:here;
            boolean nextNasal=linked&&"мн".indexOf(phones.get(i+1).sound)>=0;
            boolean isNasal="мн".indexOf(p.sound)>=0;
            boolean stop="пбтдкгцч".indexOf(p.sound)>=0;
            boolean voiced="пткфсшхцчщ ".indexOf(p.sound)<0;
            boolean affricate="цч".indexOf(p.sound)>=0;
            int release=(int)(p.ms*(affricate?.38:voiced?.79:.73));
            double gain=p.vowel()?(p.accent&&!p.weak?1:.69):isNasal?.48:p.sound=='й'?.42:
                p.sound=='р'?.86:p.sound=='л'?.61:p.sound=='в'?.37:.5;
            double center=noiseCenter(p);
            hiss.tune(center,center>3000?1300:850);
            hiss.g=Math.sin(2*Math.PI*center/HZ);
            double high=center>=4000?6300:center*1.6;
            sibilant.tune(high,1700);
            sibilant.g=Math.sin(2*Math.PI*high/HZ);
            int tongueLead=p.soft||stop?4:20;
            boolean velar="кгх".indexOf(p.sound)>=0;
            boolean intervocalic=i>0&&phones.get(i-1).vowel()&&linked&&phones.get(i+1).vowel();
            boolean trill=p.sound=='р';
            double friction="сшщ".indexOf(p.sound)>=0?.066:"жз".indexOf(p.sound)>=0?.054:
                p.sound=='в'?.038:"фх".indexOf(p.sound)>=0?.064:0;
            boolean boundary=linked&&phones.get(i+1).start>=0;
            for(int t=0;t<p.ms;t++){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int left=p.ms-t;
                // Lip rounding anticipates a vowel earlier than tongue movement. A labial
                // closure leaves the tongue comparatively free to move to the next vowel.
                double open=jaw.move(anticipate(here.jaw,next.jaw,left,stop?8:33));
                double front=tongue.move(anticipate(here.front,next.front,left,tongueLead));
                double round=lips.move(anticipate(here.round,next.round,left,58));
                double nose=velum.move(anticipate(isNasal?1:0,nextNasal?1:0,left,25));
                boolean tap=trill&&(intervocalic?Math.abs(t-.45*p.ms)<Math.min(10,p.ms*.21):
                    Math.abs(t-.26*p.ms)<p.ms*.118||Math.abs(t-.74*p.ms)<p.ms*.118);
                double closure=touch.move(stop&&t<release||tap||isNasal?1:0);
                double f1=265+555*open;
                double f2=930+1490*front-270*round;
                if(i>0&&p.vowel()&&"кг".indexOf(phones.get(i-1).sound)>=0){
                    double blend=Math.max(0,1-t/41.0);
                    f2+=blend*(phones.get(i-1).soft?2300-f2:1850-f2);
                }
                if(i>0&&p.vowel()&&phones.get(i-1).soft){
                    double blend=Math.max(0,1-t/53.0);
                    f2+=blend*(2210-f2);
                    f1+=blend*(290-f1);
                }
                first.tune(f1,115+68*nose);
                second.tune(f2,91);
                third.tune(2550+520*front-240*round-(velar?410:0),170);
                fourth.tune(3550-230*round,230);
                double burst=stop&&t>=release?(affricate?.078:(voiced?.19:.25)*Math.exp(-(t-release)*(velar?.09:.14))):0;
                noise+=.47*(burst+friction*Math.min(1,Math.min(t/22.0,left/25.0))-noise);
                double envelope=boundary&&!p.weak?Math.min(1,.14+left/36.0):1;
                if(!linked)envelope*=Math.min(1,left/27.0);
                if(p.vowel()){
                    envelope*=.86+.14*Math.sin(Math.PI*t/p.ms);
                    if(p.start>=0)envelope*=Math.min(1,.12+t/24.0);
                }
                aspiration+=.12*((voiced?.026:0)-aspiration);
                voice+=.16*((voiced?gain*envelope:0)-voice);
                double contour=p.tone+(p.endTone-p.tone)*t/p.ms;
                pitch+=.075*((contour==0?116:contour)*pitchScale-pitch);
                for(int s=0;s<SAMPLES;s++){
                    double y=sample(closure,nose,stop&&voiced);
                    double fade=i==phones.size()-1?Math.min(1,(left-s/(double)SAMPLES)/12):1;
                    int value=(int)(fade*30000*y/Math.sqrt(1+y*y));
                    pcm[2*s]=(byte)value;
                    pcm[2*s+1]=(byte)(value>>8);
                }
                out.write(pcm);
            }
        }
    }

    private static double anticipate(double current,double next,int left,int window){
        double blend=Math.max(0,1-left/(double)window);
        return current+(next-current)*blend*blend;
    }

    private static double noiseCenter(Phone p){
        switch(p.sound){
            case 'с':case 'з':case 'ц':return p.soft?5700:5100;
            case 'ш':case 'ж':return 2450;
            case 'ч':case 'щ':return 3450;
            case 'т':case 'д':return p.soft?4900:3600;
            case 'к':case 'г':case 'х':return p.soft?2600:1650;
            case 'п':case 'б':return 950;
            default:return 3850;
        }
    }

    private double white(){
        random=random*1664525+1013904223;
        return random/2147483648.0;
    }

    private double sample(double closure,double nose,boolean voiceBar){
        double air=white();
        // Asymmetric glottal flow, differentiated for lip radiation. A short
        // closing phase excites the upper resonances. Vary successive cycles.
        phase+=pitch*(1+jitter)/HZ;
        if(phase>=1){
            phase-=1;
            jitter=.009*air;
            shimmer=1+.017*white();
            openPhase=.56+.014*white();
        }
        double x=phase/openPhase;
        double glottis=x>=1?0:x<.89?.5-.5*Math.cos(Math.PI*x/.89):
            Math.cos(Math.PI*.5*(x-.89)/.11);
        double slope=(glottis-previous)*HZ/pitch;
        previous=glottis;
        flow+=.74*(slope-flow);
        double source=(flow*shimmer*.016+aspiration*glottis*air)*voice;
        double oral=fourth.tick(third.tick(second.tick(first.tick(source))));
        oral=eighth.tick(seventh.tick(sixth.tick(fifth.tick(oral))));
        double murmur=nasal.tick(source);
        double sound=1.52*((1-.99*closure)*oral+1.45*nose*murmur)
            +(voiceBar?.103*closure*Math.sin(2*Math.PI*phase):0)
            +noise*(hiss.tick(air)+.32*sibilant.tick(air)+.19*air);
        dc+=.036*(sound-dc);
        return sound-dc;
    }

    static void header(OutputStream out,int bytes,int rate) throws IOException {
        out.write("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,36+bytes);
        out.write("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,16);
        little(out,0x00010001); // PCM, mono
        little(out,rate);
        little(out,rate*2);
        little(out,0x00100002); // two bytes per frame, 16 bits per sample
        out.write("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,bytes);
    }

    private static void little(OutputStream out,int n) throws IOException {
        for(int i=0;i<32;i+=8)out.write(n>>>i);
    }
}
