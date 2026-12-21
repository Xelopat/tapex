package ru.readex.reader;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.Files;
import java.util.zip.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LibrarySearchTest {
    private static int rank(String input,String title){
        return new LibraryQuery(input).rank(CatalogRules.normalize(title));
    }

    @Test public void metadataKeepsSubstringAndSeparatesRankingTiers(){
        String book="Анджей Сапковский — Ведьмак 2";
        assertEquals(0,rank("ведь сапк",book));
        assertEquals(1,rank("dtlmvfr Сапковский",book));
        assertEquals(1,rank("руддщ", "Hello"));
        assertEquals(1,rank("rjhf,km","Корабль"));
        assertEquals(2,rank("ведьмка",book));
        assertEquals(2,rank("ведмак",book));
        assertEquals(2,rank("ведььмак",book));
        assertEquals(2,rank("ведьмок",book));
        assertEquals(2,rank("dtlmvkr",book));
        assertEquals(0,rank("Еж","Ёжик"));
        assertEquals(LibraryQuery.NONE,rank("ведьмак 3",book));
        assertEquals(LibraryQuery.NONE,rank("том","дом"));
        assertEquals(LibraryQuery.NONE,rank("ведьмак 2024","Ведьмак 2025"));
        assertEquals(LibraryQuery.NONE,rank("ведьмок неизвестный",book));
    }

    private static BookTextSearch.Hit find(String needle,String input,String format)throws Exception{
        return new BookTextSearch(needle).scan(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),format);
    }

    @Test public void markupSearchSkipsNonReadingContentAndKeepsOriginalSpelling()throws Exception{
        String fb="<FictionBook><description>тайна</description><body><p>Был <emphasis>Ёж</emphasis>&nbsp; "+
            " и де<strong>ре</strong>во.</p><!--тайна--></body><binary>тайна</binary></FictionBook>";
        assertNull(find("тайна",fb,"fb2"));
        BookTextSearch.Hit result=find("еж и дерево",fb,"fb2");
        assertEquals("Ёж и дерево",result.excerpt.substring(result.start,result.end));
        String html="<head>Ложный</head><body><script>Ложный</script><p title='Ложный'>Том &amp; Джерри</p></body>";
        assertNull(find("ложный",html,"html"));
        assertNotNull(find("Том & Джерри",html,"html"));
        assertNotNull(find("текст","<p><![CDATA[текст]]></p>","html"));
    }

    @Test public void chunkBoundariesCp1251AndCancellation()throws Exception{
        StringBuilder text=new StringBuilder();
        for(int i=0;i<8190;i++)text.append('x');
        text.append("Лесной \r\n  ко\u00adт").append(text.substring(0,300));
        BookTextSearch.Hit hit=find("лесной кот",text.toString(),"txt");
        assertEquals("Лесной кот",hit.excerpt.substring(hit.start,hit.end));
        assertTrue(hit.excerpt.length()<160);
        byte[] cp="Старая книга".getBytes(Charset.forName("windows-1251"));
        assertNotNull(new BookTextSearch("книга").scan(new ByteArrayInputStream(cp),"txt"));
        Thread.currentThread().interrupt();
        try{assertThrows(InterruptedIOException.class,()->find("лес","лес","txt"));}
        finally{Thread.interrupted();}
    }

    @Test public void stopAtFirstHitOrBinaryRatherThanReadingTheRest()throws Exception{
        byte[] data=new byte[4*1024*1024];
        byte[] first="<body><p>Точный ответ</p></body><binary>".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(first,0,data,0,first.length);
        BookTextSearch a=new BookTextSearch("ответ"),b=new BookTextSearch("другое");
        assertNotNull(a.scan(new ByteArrayInputStream(data),"fb2"));
        assertNull(b.scan(new ByteArrayInputStream(data),"fb2"));
        assertTrue(a.bytes<=16384&&b.bytes<=16384);
    }

    @Test public void archiveCarriesOnlyAnActualMemberAndIgnoresImages()throws Exception{
        File file=Files.createTempFile("search",".zip").toFile();
        try{
            try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(file))){
                for(String path:new String[]{"cover.jpg","text/volume.xhtml","word/document.xml","content.xml"}){
                    zip.putNextEntry(new ZipEntry(path));
                    zip.write((path.endsWith("jpg")?"Секрет":"<p>Сказка</p>").getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            assertNull(new BookTextSearch("секрет").archive(file,"epub"));
            assertEquals("text/volume.xhtml",new BookTextSearch("сказка").archive(file,"epub").section);
            assertEquals("text/volume.xhtml",new BookTextSearch("сказка").archive(file,"zip").entry);
            for(String type:new String[]{"epub","docx","odt"})
                assertEquals("",new BookTextSearch("сказка").archive(file,type).entry);
        }finally{Files.deleteIfExists(file.toPath());}
    }
}
