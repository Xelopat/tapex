package ru.readex.reader;

import java.io.File;

/** Command-line audition of the same Java voice used by the Android reader. */
public final class VoiceSample {
    public static void main(String[] args) throws Exception {
        File output=new File(args[0]);
        String text=args.length>1?args[1]:"Утром над рекой поднялся туман. Солнце медленно освещало дальний берег.";
        long start=System.nanoTime();
        ArticulatoryVoice.render(text,args.length>2?Integer.parseInt(args[2]):100,
            args.length>3?Integer.parseInt(args[3]):100,output);
        System.out.printf("%.2f s of audio in %.1f ms%n",
            (output.length()-44)/(2.0*ArticulatoryVoice.HZ),(System.nanoTime()-start)/1e6);
    }
}
