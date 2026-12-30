package app.bolipi.speech;

parcelable EngineResult {
    String text;
    /** The same text cut where the speaker changed language: partTexts[i] is in partLanguages[i]. */
    String[] partTexts;
    String[] partLanguages;
    String language;
    int audioMs;
    /** From the end of the audio to this result. */
    int finishMs;
    /** All time spent recognising, loading excluded. */
    int busyMs;
    int loadMs;
}
