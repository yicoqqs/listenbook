package android.os;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Handler {
    private final LinkedBlockingQueue<Runnable> messages = new LinkedBlockingQueue<>();
    public Handler(Looper looper) {}
    public boolean post(Runnable r) { return messages.offer(r); }
    public void removeCallbacksAndMessages(Object unused) { messages.clear(); }
    public void dispatchOne() throws InterruptedException {
        Runnable pending = messages.poll(4, TimeUnit.SECONDS);
        if (pending == null) throw new AssertionError("no callback in 4s");
        pending.run();
    }
    public void dispatchRemaining() {
        Runnable pending;
        while ((pending = messages.poll()) != null) pending.run();
    }
}
