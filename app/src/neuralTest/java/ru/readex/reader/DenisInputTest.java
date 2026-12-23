package ru.readex.reader;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class DenisInputTest {
    @Test public void mapsVoicingStressSoftnessAndSentenceBoundary(){
        assertArrayEquals(new long[]{1,0,17,0,120,0,27,0,25,0,10,0,2},
            DenisInput.split("Дом.").get(0).ids());
        assertArrayEquals(new long[]{1,0,25,0,119,0,120,0,85,0,32,0,13,0,2},
            DenisInput.split("Мёд?").get(0).ids());
    }

    @Test public void keepsUtf16OffsetsAcrossPausesAndExpandedDigits(){
        String text="📚 Мама, 12. Ещё!";
        List<DenisInput> parts=DenisInput.split(text);
        assertEquals(2,parts.size());
        int count=0;
        for(DenisInput part:parts){
            int last=-1;
            for(int i=0;i<part.words.size();i++){
                RussianSpeech.Phone p=part.words.get(i);
                assertEquals(new String[]{"Мама","12","Ещё"}[count++],text.substring(p.start,p.end));
                int position=part.positions.get(i);
                assertTrue(position>last&&position<part.ids().length);
                last=position;
            }
        }
        assertEquals(3,count);
    }

    @Test public void capsLongInputsWithoutLosingWords(){
        StringBuilder text=new StringBuilder();
        for(int i=0;i<500;i++)text.append('8');
        text.append(" Ветер.");
        List<DenisInput> chunks=DenisInput.split(text.toString());
        assertTrue(chunks.size()>1);
        int words=0;
        for(DenisInput chunk:chunks){
            long[] ids=chunk.ids();
            assertTrue(ids.length<=512);
            assertEquals(2,ids[ids.length-1]);
            words+=chunk.words.size();
        }
        assertEquals(2,words);
    }
}
