package app.whispr.speech;

oneway interface ITranslationListener {
    /** Null if it could not be translated. */
    void onTranslated(@nullable String text);
}
