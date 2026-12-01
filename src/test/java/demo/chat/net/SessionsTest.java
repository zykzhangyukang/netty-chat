package demo.chat.net;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SessionsTest {
    @Test
    public void logoutClosesOnlyChannelsUsingRevokedToken() {
        Sessions sessions = new Sessions();
        EmbeddedChannel first = new EmbeddedChannel();
        EmbeddedChannel second = new EmbeddedChannel();
        EmbeddedChannel otherLogin = new EmbeddedChannel();
        first.attr(SessionUser.KEY).set(new SessionUser(1, "alice", "old"));
        second.attr(SessionUser.KEY).set(new SessionUser(1, "alice", "old"));
        otherLogin.attr(SessionUser.KEY).set(new SessionUser(1, "alice", "new"));
        sessions.add(1, first);
        sessions.add(1, second);
        sessions.add(1, otherLogin);
        sessions.revokeToken("old");
        assertFalse(first.isOpen());
        assertFalse(second.isOpen());
        assertTrue(otherLogin.isOpen());
        first.finishAndReleaseAll();
        second.finishAndReleaseAll();
        otherLogin.finishAndReleaseAll();
    }

    @Test
    public void reconnectAndDisconnectDoNotLoseLiveChannel() throws Exception {
        Sessions sessions = new Sessions();
        for (int i = 0; i < 200; i++) {
            EmbeddedChannel oldChannel = new EmbeddedChannel();
            EmbeddedChannel newChannel = new EmbeddedChannel();
            sessions.add(1, oldChannel);
            CountDownLatch start = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<Throwable>();
            Thread remove = new Thread(() -> {
                try { start.await(); sessions.remove(1, oldChannel); }
                catch (Throwable e) { error.set(e); }
            });
            Thread add = new Thread(() -> {
                try { start.await(); sessions.add(1, newChannel); }
                catch (Throwable e) { error.set(e); }
            });
            remove.start(); add.start(); start.countDown();
            remove.join(); add.join();
            if (error.get() != null) { throw new AssertionError(error.get()); }
            assertTrue(sessions.isOnline(1));
            assertEquals(1, sessions.connectionCount());
            sessions.remove(1, newChannel);
            oldChannel.finishAndReleaseAll();
            newChannel.finishAndReleaseAll();
        }
    }
}
