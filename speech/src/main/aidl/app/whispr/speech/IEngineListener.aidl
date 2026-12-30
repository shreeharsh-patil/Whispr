package app.whispr.speech;

import app.whispr.speech.EngineResult;

oneway interface IEngineListener {
    void onText(String committed, String provisional, String language);
    void onResult(in EngineResult result);
    void onFailure(int code, String message);
}
