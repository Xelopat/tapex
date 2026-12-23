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
            case 'а':return new Target(.98,.29,0);
            case 'о':return new Target(.53,.13,.86);
            case 'у':return new Target(.09,.04,1);
            case 'ы':return new Target(.18,.37,0);
            case 'и':return new Target(.05,1,0);
            case 'э':return new Target(.48,.74,0);
            case 'й':return new Target(.02,1,0);
            case 'ш':case 'ж':return new Target(.21,.32,.5);
            case 'ч':case 'щ':return new Target(.15,.83,.26);
            case 'л':return new Target(.23,p.soft?.87:.09,0);
            case 'п':case 'б':case 'м':case 'ф':case 'в':
                return new Target(.21,p.soft?.83:.13,.18);
            case 'к':case 'г':case 'х':return new Target(.19,p.soft?.9:.49,0);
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

    private final Muscle jaw=new Muscle(.25,.095),tongue=new Muscle(.4,.14),
        lips=new Muscle(0,.085),velum=new Muscle(0,.16),touch=new Muscle(0,.38);
    private final Resonator first=new Resonator(),second=new Resonator(),third=new Resonator(),
        fourth=new Resonator(),nasal=new Resonator(),hiss=new Resonator();
    private double phase,flow,previous,dc,voice,noise,pitch=125;
    private int random=718291;

    // Parallel damped sinusoids. Preserve filter history when the tract changes shape.
    private static final class Resonator {
        double a,b,g,y1,y2;
        void tune(double hz,double bandwidth){
            double r=Math.exp(-Math.PI*bandwidth/HZ);
            double angle=2*Math.PI*hz/HZ;
            a=2*r*Math.cos(angle);
            b=r*r;
            g=Math.sin(angle);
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
            header(out,frames*2);
            synth.speak(out,phones,Math.max(50,Math.min(200,pitchPercent))/100.0);
        }
        return timing;
    }

    private void speak(OutputStream out,List<Phone> phones,double pitchScale) throws IOException {
        pitch=125*pitchScale;
        nasal.tune(265,95);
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
            int release=(int)(p.ms*(affricate?.38:.76));
            double gain=p.vowel()?(p.accent?1:.67):isNasal?.61:p.sound=='й'?.57:
                "лр".indexOf(p.sound)>=0?.77:.46;
            double center=noiseCenter(p);
            hiss.tune(center,center>3000?1300:850);
            int tongueLead=!p.soft&&"пбмфв".indexOf(p.sound)>=0?62:26;
            double friction="сзшжщ".indexOf(p.sound)>=0?.14:"фвх".indexOf(p.sound)>=0?.084:0;
            boolean boundary=linked&&phones.get(i+1).start>=0;
            for(int t=0;t<p.ms;t++){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int left=p.ms-t;
                // Lip rounding anticipates a vowel earlier than tongue movement. A labial
                // closure leaves the tongue comparatively free to move to the next vowel.
                double open=jaw.move(anticipate(here.jaw,next.jaw,left,38));
                double front=tongue.move(anticipate(here.front,next.front,left,tongueLead));
                double round=lips.move(anticipate(here.round,next.round,left,58));
                double nose=velum.move(anticipate(isNasal?1:0,nextNasal?1:0,left,25));
                boolean tap=p.sound=='р'&&(t>p.ms*.18&&t<p.ms*.43||t>p.ms*.66&&t<p.ms*.89);
                double closure=touch.move(stop&&t<release||tap||isNasal?1:0);
                double f1=260+540*open;
                double f2=940+1390*front-300*round;
                first.tune(f1,72+45*nose);
                second.tune(f2,98);
                third.tune(2550+520*front-240*round,145);
                fourth.tune(3550-230*round,230);
                double burst=stop&&t>=release?(affricate?.15:.31*Math.exp(-(t-release)*.13)):0;
                noise+=.34*(burst+friction-noise);
                double envelope=boundary?Math.min(1,.27+left/28.0):1;
                voice+=.16*((voiced?gain*envelope:0)-voice);
                double accent=p.accent?9*Math.sin(2*Math.PI*t/p.ms):0;
                pitch+=.04*((p.tone==0?125:p.tone+accent)*pitchScale-pitch);
                for(int s=0;s<SAMPLES;s++){
                    double y=sample(closure,nose);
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
            case 'т':case 'д':return 4400;
            case 'к':case 'г':case 'х':return p.soft?2600:1650;
            case 'п':case 'б':return 950;
            default:return 3850;
        }
    }

    private double sample(double closure,double nose){
        random=random*1664525+1013904223;
        double air=random/2147483648.0;
        // A periodic glottal closure with fractional timing, spectral tilt and aspiration.
        phase+=pitch/HZ;
        if(phase>=1){
            phase-=1;
            previous=phase*HZ/pitch;
            flow+=1-previous;
        }else{
            flow+=previous;
            previous=0;
        }
        double source=(flow+.003*air)*voice;
        flow*=.54;
        double oral=first.tick(source)-.64*second.tick(source)+.37*third.tick(source)-.16*fourth.tick(source);
        double murmur=nasal.tick(source);
        double sound=.31*((1-.96*closure)*oral+.85*nose*murmur)+noise*(hiss.tick(air)+.2*air);
        dc+=.018*(sound-dc);
        return sound-dc;
    }

    private static void header(OutputStream out,int bytes) throws IOException {
        out.write("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,36+bytes);
        out.write("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,16);
        little(out,0x00010001); // PCM, mono
        little(out,HZ);
        little(out,HZ*2);
        little(out,0x00100002); // two bytes per frame, 16 bits per sample
        out.write("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        little(out,bytes);
    }

    private static void little(OutputStream out,int n) throws IOException {
        for(int i=0;i<32;i+=8)out.write(n>>>i);
    }
}
