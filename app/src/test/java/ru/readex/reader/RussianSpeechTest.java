package ru.readex.reader;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class RussianSpeechTest {
    @Test public void acceptsOnlyRussianOrUnspecifiedLanguage(){
        assertTrue(LocalSpeechJob.supports("ru-RU"));
        assertTrue(LocalSpeechJob.supports(""));
        assertTrue(LocalSpeechJob.supports("rus"));
        assertFalse(LocalSpeechJob.supports("en-US"));
    }

    @Test public void stressSoftnessGlidesAndDevoicing(){
        List<RussianSpeech.Phone> p=RussianSpeech.plan("мёд");
        assertTrue(p.get(0).soft);
        assertTrue(p.get(1).accent);
        assertEquals('о',p.get(1).sound);
        assertEquals('т',p.get(2).sound);
        assertEquals('й',RussianSpeech.plan("ёлка").get(0).sound);
        assertTrue(RussianSpeech.plan("молоко").get(5).accent);
    }

    private static void stress(String sentence,String target,int syllable){
        int count=0;
        boolean inside=false;
        for(RussianSpeech.Phone p:RussianSpeech.plan(sentence)){
            if(p.start>=0)inside=sentence.substring(p.start,p.end).equals(target);
            if(inside&&p.vowel()){
                count++;
                if(p.accent){assertEquals(sentence,syllable,count);return;}
            }
        }
        fail(sentence);
    }

    @Test public void neighbouringWordsDisambiguateStress(){
        stress("Дверной замок.","замок",2);
        stress("Замок короля.","Замок",1);
        stress("Он стоит рядом.","стоит",2);
        stress("Сколько стоит билет?","стоит",1);
        stress("Я плачу картой.","плачу",2);
        stress("Я плачу от счастья.","плачу",1);
        stress("Пшеничная мука.","мука",2);
        stress("Сущая мука.","мука",1);
        stress("Дорога домой.","Дорога",2);
        stress("Она мне дорога.","дорога",3);
        stress("Уже поздно.","Уже",2);
        stress("Чуть уже.","уже",1);
        stress("На вершине горы.","горы",2);
    }

    @Test public void punctuationAndExplicitMarksOverrideNeighbours(){
        stress("Дверной за\u0301мок.","за\u0301мок",1);
        stress("Дверной. Замок короля.","Замок",1);
        stress("Я плачу\u0301 от души.","плачу\u0301",2);
    }
}
