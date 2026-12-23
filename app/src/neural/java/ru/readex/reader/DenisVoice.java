package ru.readex.reader;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** Optional on-device acoustic model. Serialize inference to bound memory during seeks. */
final class DenisVoice {
    static final boolean AVAILABLE=true;
    private static final int HZ=22050;
    private static OrtSession session;

    private static OrtSession open(Context context,OrtEnvironment env) throws IOException,OrtException {
        try(FileInputStream stream=new FileInputStream(VoicePacks.model(context));
            OrtSession.SessionOptions opts=new OrtSession.SessionOptions()){
            opts.setIntraOpNumThreads(3);
            opts.setInterOpNumThreads(1);
            opts.setMemoryPatternOptimization(false);
            opts.setCPUArenaAllocator(false);
            ByteBuffer model=stream.getChannel().map(FileChannel.MapMode.READ_ONLY,
                0,stream.getChannel().size());
            return env.createSession(model,opts);
        }
    }

    static synchronized void release(){
        if(session==null)return;
        try{session.close();}catch(OrtException ignored){}
        session=null;
    }

    private static void writeHeader(FileOutputStream out,int frames) throws IOException {
        int bytes=frames*2;
        ByteBuffer header=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x46464952).putInt(36+bytes).putInt(0x45564157); // RIFF, WAVE
        header.putInt(0x20746d66).putInt(16).putShort((short)1).putShort((short)1); // PCM mono
        header.putInt(HZ).putInt(HZ*2).putShort((short)2).putShort((short)16);
        header.putInt(0x61746164).putInt(bytes); // data
        out.write(header.array());
    }

    static synchronized SpeechTiming render(Context context,String text,int rate,File file) throws IOException {
        SpeechTiming timing=new SpeechTiming();
        timing.sampleRate(HZ);
        int frames=0;
        float speed=Math.max(.5f,Math.min(3f,rate/100f));
        // Avoid squeezing consonants too much on faster settings.
        float length=speed<=1?1.05f/speed:1.05f/(1+.85f*(speed-1));
        float[] controls={.58f,length,.31f};
        try(FileOutputStream out=new FileOutputStream(file)){
            writeHeader(out,0);
            OrtEnvironment env=OrtEnvironment.getEnvironment();
            if(session==null)session=open(context,env);
            for(DenisInput part:DenisInput.split(text)){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                long[] ids=part.ids();
                try(OnnxTensor tokens=OnnxTensor.createTensor(env,LongBuffer.wrap(ids),new long[]{1,ids.length});
                    OnnxTensor lengths=OnnxTensor.createTensor(env,LongBuffer.wrap(new long[]{ids.length}),new long[]{1});
                    OnnxTensor scales=OnnxTensor.createTensor(env,FloatBuffer.wrap(controls),new long[]{3})){
                    Map<String,OnnxTensor> inputs=new HashMap<>();
                    inputs.put("input",tokens);
                    inputs.put("input_lengths",lengths);
                    inputs.put("scales",scales);
                    try(OrtSession.Result result=session.run(inputs)){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                        FloatBuffer samples=((OnnxTensor)result.get(0)).getFloatBuffer();
                        float[] audio=new float[samples.remaining()];
                        samples.get(audio);
                        FloatBuffer durations=((OnnxTensor)result.get(1)).getFloatBuffer();
                        int cursor=0;
                        for(int i=0;i<ids.length;i++){
                            if(cursor<part.words.size()&&part.positions.get(cursor)==i){
                                RussianSpeech.Phone p=part.words.get(cursor++);
                                timing.add(p.start,p.end,frames);
                            }
                            // The decoder upsamples one alignment frame into 256 samples.
                            frames+=256*Math.round(durations.get(i));
                        }
                        // Gentle treble lift before peak normalization for consonant detail.
                        float peak=.05f,low=0;
                        for(int i=0;i<audio.length;i++){
                            float y=audio[i];
                            low+=.35f*(y-low);
                            y+=.58f*(y-low);
                            audio[i]=y;
                            peak=Math.max(peak,Math.abs(y));
                        }
                        ByteBuffer pcm=ByteBuffer.allocate(2*audio.length).order(ByteOrder.LITTLE_ENDIAN);
                        for(float y:audio)pcm.putShort((short)(y*27700/peak));
                        out.write(pcm.array());
                    }
                }
            }
            if(frames==0){
                frames=HZ/10;
                out.write(new byte[frames*2]);
            }
            if(out.getChannel().position()!=44+2L*frames)throw new IOException("Unexpected voice alignment");
            out.getChannel().position(0);
            writeHeader(out,frames);
        }catch(OrtException e){throw new IOException(e);}
        return timing;
    }
}
