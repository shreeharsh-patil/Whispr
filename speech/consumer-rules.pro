# Called from C by name.
-keep class app.whispr.speech.Native { native <methods>; }
-keep class app.whispr.speech.EngineException { <init>(java.lang.String); }
