# JNI: app/src/main/cpp/voxnexus_mt_jni.cpp looks these up by name, so R8 must keep them as they are.
-keepclasseswithmembernames,includedescriptorclasses class ai.voxnexus.mt.demo.engine.NativeBridge {
    native <methods>;
}
-keep class ai.voxnexus.mt.demo.engine.NativeResult {
    <init>(java.lang.String, int, int, boolean, boolean, double, double, double, double);
}
-keep class ai.voxnexus.mt.demo.engine.VoxNexusMtException {
    <init>(int, java.lang.String);
}
-keep interface ai.voxnexus.mt.demo.engine.PartialListener {
    boolean onPartial(java.lang.String);
}
