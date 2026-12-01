package demo.chat.net;

/** 固定窗口计数器,非线程安全,每个对象只在单个连接的业务线程里使用,或加外部同步。 */
final class RateLimiter {
    private final int max;
    private final long windowMs;
    private long windowStart;
    private int count;

    RateLimiter(int max, long windowMs) {
        this.max = max;
        this.windowMs = windowMs;
    }

    synchronized boolean tryAcquire() {
        long now = System.currentTimeMillis();
        if (now - windowStart >= windowMs) {
            windowStart = now;
            count = 0;
        }
        return ++count <= max;
    }
}
