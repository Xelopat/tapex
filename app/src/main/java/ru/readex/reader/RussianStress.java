package ru.readex.reader;

import java.io.*;
import java.nio.LongBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Memory mapped pronunciation table. Only non-default forms consume slots. */
final class RussianStress {
    private static final int SLOTS=1<<22;
    static final int SIZE=SLOTS*8;
    private static volatile LongBuffer index;

    static synchronized void open(File file) throws IOException {
        if(index!=null||file.length()!=SIZE)return;
        try(FileInputStream in=new FileInputStream(file)){
            index=in.getChannel().map(FileChannel.MapMode.READ_ONLY,0,SIZE).asLongBuffer();
        }
    }

    private static long key(String text,int from,int end){
        long h=0xcbf29ce484222325L;
        for(int i=from;i<end;i++)h=(h^text.charAt(i))*0x100000001b3L;
        return (h^(h>>>32))<<8;
    }

    private static int slot(LongBuffer table,long key){
        int pos=(int)(key>>>8)&(SLOTS-1);
        for(int i=0;i<SLOTS;i++){
            long entry=table.get(pos);
            if(entry==0||(entry&~255L)==key)return pos;
            pos=(pos+1)&(SLOTS-1);
        }
        throw new IllegalStateException("Full pronunciation table");
    }

    // Low 7 bits count stressed syllables from the right, high bit restores ё.
    static int lookup(String word){
        LongBuffer table=index;
        if(table==null)return 0;
        return (int)table.get(slot(table,key(word,0,word.length())))&255;
    }

    static void build(File accents,File yo,File destination) throws IOException {
        try(RandomAccessFile out=new RandomAccessFile(destination,"rw")){
            out.setLength(0);
            out.setLength(SIZE);
            MappedByteBuffer map=out.getChannel().map(FileChannel.MapMode.READ_WRITE,0,SIZE);
            LongBuffer table=map.asLongBuffer();
            read(table,accents,'+');
            read(table,yo,'ё');
            map.force();
        }
    }

    // Both pinned gzip files contain a flat JSON object, one quoted pair per line.
    private static void read(LongBuffer table,File source,char mark) throws IOException {
        try(BufferedReader in=new BufferedReader(new InputStreamReader(
            new GZIPInputStream(new FileInputStream(source),65536),StandardCharsets.UTF_8),65536)){
            String line;
            while((line=in.readLine())!=null){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int first=line.indexOf('"')+1,end=line.indexOf('"',first);
                if(first==0||end<=first)continue;
                int stress=line.indexOf(mark,end);
                if(stress<0||line.indexOf(mark,stress+1)>=0)continue;
                int n=0;
                for(int i=stress;i<line.length();i++)if("аоуыэияёюе".indexOf(line.charAt(i))>=0)n++;
                if(n==0||n>127||mark=='+'&&n==2)continue;
                long key=key(line,first,end);
                table.put(slot(table,key),key|n|(mark=='ё'?128:0));
            }
        }
    }
}
