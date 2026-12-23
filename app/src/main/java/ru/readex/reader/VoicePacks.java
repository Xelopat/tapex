package ru.readex.reader;

import android.content.Context;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Fixed source revisions, validated before unpacking. No book text is sent. */
final class VoicePacks {
    private static final String DICT="https://huggingface.co/ruaccent/accentuator/resolve/b78ae5ea1e62beaf138bed1865cd8c3b0b5ca855/dictionary/";
    private static final String VOICE="https://huggingface.co/rhasspy/piper-voices/resolve/97f2183611472245675bc257b5849a85ad0e853e/ru/ru_RU/denis/medium/ru_RU-denis-medium.onnx";
    private static final int MODEL_BYTES=63221984;
    private static final int ACCENTS=20954156,YO=548914;
    static File index(Context c){return new File(c.getNoBackupFilesDir(),"stress-v1.bin");}
    static File model(Context c){return new File(c.getNoBackupFilesDir(),"denis-v1.onnx");}
    static boolean ready(Context c){return downloadMb(c)==0;}

    static int downloadMb(Context c){
        int dict=index(c).length()==RussianStress.SIZE?0:ACCENTS+YO;
        int voice=model(c).length()==MODEL_BYTES+56?0:MODEL_BYTES;
        return (dict+voice+999999)/1000000;
    }

    static synchronized void install(Context c,IntConsumer progress) throws IOException {
        boolean dictionary=index(c).length()!=RussianStress.SIZE;
        int base=dictionary?ACCENTS+YO:0;
        int total=base+(model(c).length()!=MODEL_BYTES+56?MODEL_BYTES:0);
        File tmp=c.getCacheDir();
        OkHttpClient client=new OkHttpClient.Builder().followSslRedirects(false)
            .connectTimeout(15,TimeUnit.SECONDS).readTimeout(40,TimeUnit.SECONDS).build();
        if(dictionary){
            File accents=new File(tmp,"voice-accents.part"),yo=new File(tmp,"voice-yo.part");
            File table=new File(tmp,"voice-index.part");
            try{
                fetch(client,DICT+"accents.json.gz",accents,ACCENTS,
                    "aa460ebba90de00fbbf3d41d121961f605b98667e45efb7920f127473b15515e",n->progress.accept(n/(total/100)));
                fetch(client,DICT+"yo_words.json.gz",yo,YO,
                    "a19fa89a964a0691d9fe4ee384783e3934904891843d8f59a1c480d67947a82a",n->progress.accept((ACCENTS+n)/(total/100)));
                progress.accept(-1);
                RussianStress.build(accents,yo,table);
                publish(table,index(c));
            }finally{accents.delete();yo.delete();table.delete();}
        }
        if(!ready(c)){
            File voice=new File(tmp,"voice-denis.part");
            try{
                fetch(client,VOICE,voice,MODEL_BYTES,
                    "879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841",n->progress.accept((base+n)/(total/100)));
                exposeDurations(voice);
                publish(voice,model(c));
            }finally{voice.delete();}
        }
    }

    private static void publish(File tmp,File file) throws IOException {
        Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }

    private static void fetch(OkHttpClient client,String url,File file,int length,String digest,
                              IntConsumer notify) throws IOException {
        MessageDigest sha;
        try{sha=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        Request request=new Request.Builder().url(url).header("Accept-Encoding","identity").build();
        try(Response r=client.newCall(request).execute()){
            if(!r.isSuccessful()||r.body()==null)throw new IOException("Voice pack HTTP "+r.code());
            try(InputStream input=r.body().byteStream();FileOutputStream stream=new FileOutputStream(file)){
                byte[] buffer=new byte[65536];
                int total=0,last=0;
                for(int n;(n=input.read(buffer))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    total+=n;
                    if(total>length)throw new IOException("Oversized voice pack");
                    sha.update(buffer,0,n);
                    stream.write(buffer,0,n);
                    if(total-last>=262144){notify.accept(total);last=total;}
                }
                if(total!=length||!digest.equals(BookContent.hex(sha.digest())))throw new IOException("Voice pack checksum");
            }
        }
    }

    // Only the verified revision above. Insert one ONNX GraphProto.output ValueInfo
    // for /Ceil_output_0, float[batch_size,1,phonemes], just before value_info.
    // The existing graph length varint grows by 56 without carrying to the next byte.
    private static void exposeDurations(File file) throws IOException {
        byte[] output=Base64.getDecoder().decode("YjYKDi9DZWlsX291dHB1dF8wEiQKIggBEh4KDBIKYmF0Y2hfc2l6ZQoCCAEKChIIcGhvbmVtZXM=");
        try(RandomAccessFile graph=new RandomAccessFile(file,"rw")){
            int offset=63037130;
            byte[] tail=new byte[MODEL_BYTES-offset];
            graph.seek(offset);
            graph.readFully(tail);
            graph.seek(offset);
            graph.write(output);
            graph.write(tail);
            graph.seek(19);
            graph.writeByte(0xc3+output.length);
        }
    }
}
