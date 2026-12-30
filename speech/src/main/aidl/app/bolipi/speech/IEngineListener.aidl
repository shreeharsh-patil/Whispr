package app.bolipi.speech;

import app.bolipi.speech.EngineResult;

oneway interface IEngineListener {
    void onText(String committed, String provisional, String language);
    void onResult(in EngineResult result);
    void onFailure(int code, String message);
}
