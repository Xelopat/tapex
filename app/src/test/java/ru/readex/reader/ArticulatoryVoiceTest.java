package ru.readex.reader;

import java.io.File;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class ArticulatoryVoiceTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();

    private byte[] render(String text,int speed,int pitch) throws Exception {
        File file=folder.newFile();
        ArticulatoryVoice.render(text,speed,pitch,file);
        return Files.readAllBytes(file.toPath());
    }

    @Test public void acceptsOnlyRussianOrUnspecifiedLanguage(){
        assertTrue(LocalSpeechJob.supports("ru-RU"));
        assertTrue(LocalSpeechJob.supports(""));
        assertTrue(LocalSpeechJob.supports("rus"));
        assertFalse(LocalSpeechJob.supports("en-US"));
    }

    @Test public void stressSoftnessGlidesAndDevoicing(){
        List<RussianSpeech.Phone> p=RussianSpeech.plan("мёд",100);
        assertTrue(p.get(0).soft);
        assertTrue(p.get(1).accent);
        assertEquals('о',p.get(1).sound);
        assertEquals('т',p.get(2).sound);
        assertEquals('й',RussianSpeech.plan("ёлка",100).get(0).sound);
        assertTrue(RussianSpeech.plan("замо\u0301к",100).get(3).accent);
        assertTrue(RussianSpeech.plan("молоко",100).get(5).accent);
    }

    @Test public void anticipationBeforeTheVowelAndCarryOverAfterIt() throws Exception {
        byte[] ma=render("ма",100,100),mu=render("му",100,100);
        // Same initial state. The lips begin rounding during /m/, before /u/ starts.
        int onset=44+RussianSpeech.plan("ма",100).get(0).ms*32;
        assertArrayEquals(Arrays.copyOf(ma,44+10*32),Arrays.copyOf(mu,44+10*32));
        assertFalse(Arrays.equals(Arrays.copyOf(ma,onset),Arrays.copyOf(mu,onset)));
        int next=44+RussianSpeech.plan("ам",100).get(0).ms*32;
        assertFalse(Arrays.equals(Arrays.copyOfRange(render("ам",100,100),next,next+320),
                                  Arrays.copyOfRange(render("ум",100,100),next,next+320)));
    }

    @Test public void wordFramesFollowTheOriginalTextAtDifferentSpeeds() throws Exception {
        String text="«Я», 12. Ещё!";
        for(int speed:new int[]{50,100,300}){
            File file=folder.newFile();
            SpeechTiming timing=ArticulatoryVoice.render(text,speed,100,file);
            timing.finish(text.length());
            int ms=0,index=0;
            for(RussianSpeech.Phone p:RussianSpeech.plan(text,speed)){
                if(p.start>=0){
                    assertEquals(index,timing.at(ms));
                    if(index>0)assertEquals(index-1,timing.at(ms-1));
                    assertEquals(new String[]{"Я","12","Ещё"}[index],text.substring(timing.start(index),timing.end(index)));
                    index++;
                }
                ms+=p.ms;
            }
            assertEquals(3,index);
            assertEquals(44+ms*32,file.length());
        }
    }

    @Test public void producesAudibleMonoPcmWithIndependentPitchAndSpeed() throws Exception {
        byte[] wav=render("Привет!",100,100);
        ByteBuffer b=ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(wav.length-8,b.getInt(4));
        assertEquals(1,b.getShort(22));
        assertEquals(16000,b.getInt(24));
        assertEquals(16,b.getShort(34));
        assertEquals(wav.length-44,b.getInt(40));
        int max=0;
        for(int i=44;i<wav.length;i+=2)max=Math.max(max,Math.abs((int)b.getShort(i)));
        assertTrue(max>4000&&max<32767);
        byte[] higher=render("Привет!",100,140);
        assertEquals(wav.length,higher.length);
        assertFalse(Arrays.equals(wav,higher));
        assertTrue(render("Привет!",200,100).length<wav.length);
    }

    @Test public void interruptionStopsRendering() throws Exception {
        File file=folder.newFile();
        Thread.currentThread().interrupt();
        try{
            assertThrows(InterruptedIOException.class,()->ArticulatoryVoice.render("Пример",100,100,file));
        }finally{Thread.interrupted();}
    }
}
