package ru.readex.reader;

import android.content.Context;
import java.io.File;
import java.io.IOException;

/** Android-only builds exclude the neural runtime. */
final class DenisVoice {
    static final boolean AVAILABLE=false;
    static void release(){}
    static SpeechTiming render(Context context,String text,int rate,File file) throws IOException {
        throw new IOException("Denis voice not bundled");
    }
}
