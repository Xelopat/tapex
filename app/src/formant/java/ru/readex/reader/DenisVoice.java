package ru.readex.reader;

import android.content.Context;
import java.io.File;
import java.io.IOException;

/** The standard build has no neural runtime or voice pack. */
final class DenisVoice {
    static final boolean AVAILABLE=false;
    static void release(){}
    static SpeechTiming render(Context context,String text,int rate,File file) throws IOException {
        throw new IOException("Denis voice not bundled");
    }
}
