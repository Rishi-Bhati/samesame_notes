package spike;

public final class Crdt {
    static { System.load(System.getProperty("crdt.so")); }
    public static native long create(int lib);
    public static native long load(int lib, byte[] bytes);
    public static native void free(long h);
    public static native void insert(long h, int pos, String s);
    public static native void mark(long h, int start, int end, String key, String valOrNullForBool);
    public static native void commit(long h);
    public static native byte[] exportDelta(long h);
    public static native byte[] snapshot(long h);
    public static native void importUpdate(long h, byte[] b);
    public static native String text(long h);
    public static native int runCount(long h);
}
