package app.whispr.speech;

/** What to recognise: languages[i] is decoded with the pack at packs[i]; the first is the likeliest. */
parcelable EngineRequest {
    String[] languages;
    String[] packs;
    String[] hotWords;
    boolean live;
    /** Less work per second of speech, for a hot phone or a nearly empty battery. */
    boolean economy;
}
