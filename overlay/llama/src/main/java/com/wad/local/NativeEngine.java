package com.wad.local;
public final class NativeEngine {
    static { System.loadLibrary("wad"); }
    public static native void resetCancel();
    public static native void cancel();
    public static native String generate(String path, byte[][] turns, boolean thinking, int context, int limit, float temperature, int threads, int topK, float topP, Sink sink);
    public interface Sink { void token(byte[] bytes); }
}
