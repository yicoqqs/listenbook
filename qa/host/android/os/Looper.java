package android.os;

/** Host-only. The test explicitly pumps Handler callbacks from its main thread. */
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
