package app.whispr.speech;

import app.whispr.speech.EngineRequest;
import app.whispr.speech.IEngineListener;
import app.whispr.speech.ITranslationListener;

oneway interface IEngine {
    /** Reads 16-bit little-endian 16 kHz mono from audio until its end, then reports the result. */
    void start(in EngineRequest request, in ParcelFileDescriptor audio, IEngineListener listener);
    /** The recording has stopped: whatever is still in the pipe should be read as fast as possible. */
    void hurry();
    void cancel();
    /** Loads the packs so that the next start is quick. */
    void warmUp(in EngineRequest request);
    /** Runs text through one model after the other, for example Hindi to English to Marathi. */
    void translate(String text, in String[] models, in String[] vocabularies, ITranslationListener listener);
    void unload();
}
