package demo.chat;

import com.google.gson.JsonObject;
import demo.chat.auth.Principal;
import demo.chat.dao.Db;
import demo.chat.msg.MessageTypeRegistry;
import demo.chat.service.BizException;
import demo.chat.service.ChatService;
import demo.chat.service.LocalFileStorage;
import demo.chat.service.MessageService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.sql.PreparedStatement;
import java.util.Collections;

import static org.junit.Assert.*;

public class MessageServiceTest {
    private File dir;
    private Db db;
    private ChatService chat;
    private MessageService msgs;
    private long alice, bob, carol, conv;

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("chat-test").toFile();
        db = new Db(new File(dir, "t.db").getPath());
        chat = new ChatService(db, new LocalFileStorage(new File(dir, "files").getPath()));
        msgs = new MessageService(db, MessageTypeRegistry.defaults(), chat);
        alice = chat.provision(new Principal("a", "alice", null)).id;
        bob = chat.provision(new Principal("b", "bob", null)).id;
        carol = chat.provision(new Principal("c", "carol", null)).id;
        conv = chat.openSingle(alice, bob);
    }

    @After
    public void tearDown() {
        File[] fs = dir.listFiles();
        if (fs != null) { for (File f : fs) { deleteAll(f); } }
        dir.delete();
    }

    private static void deleteAll(File f) {
        File[] c = f.listFiles();
        if (c != null) { for (File x : c) { deleteAll(x); } }
        f.delete();
    }

    private static JsonObject text(String t) {
        JsonObject o = new JsonObject();
        o.addProperty("text", t);
        return o;
    }

    private MessageService.SendResult text(long user, String cid, String t) {
        return msgs.send(user, conv, cid, 1, text(t), null, Collections.<Long>emptyList());
    }

    @Test
    public void seqIncreases() {
        assertEquals(1L, text(alice, "c1", "a").msg.seq.longValue());
        assertEquals(2L, text(bob, "c2", "b").msg.seq.longValue());
    }

    @Test
    public void duplicateClientMsgIdReturnsSameMessage() {
        MessageService.SendResult a = text(alice, "same", "a");
        MessageService.SendResult b = text(alice, "same", "a");
        assertTrue(b.duplicate);
        assertEquals(a.msg.seq, b.msg.seq);
        assertEquals(1, msgs.history(alice, conv, 0, 50).msgs.size());
    }

    @Test
    public void readCursorOnlyMovesForward() {
        text(alice, "c1", "1"); text(alice, "c2", "2"); text(alice, "c3", "3");
        assertEquals(3L, msgs.markRead(bob, conv, 3).seq);
        assertEquals(-1L, msgs.markRead(bob, conv, 1).seq);
        assertEquals(3L, chat.convItem(conv, bob).conv.lastReadSeq.longValue());
    }

    @Test
    public void unreadCountComesFromSeqGap() {
        text(alice, "c1", "1"); text(alice, "c2", "2");
        long unread = chat.convItem(conv, bob).conv.maxSeq - chat.convItem(conv, bob).conv.lastReadSeq;
        assertEquals(2L, unread);
        msgs.markRead(bob, conv, 2);
        assertEquals(0L, chat.convItem(conv, bob).conv.maxSeq - chat.convItem(conv, bob).conv.lastReadSeq);
    }

    @Test(expected = BizException.class)
    public void nonMemberCannotSend() {
        text(carol, "x", "hi");
    }

    @Test(expected = BizException.class)
    public void clientCannotSendSystemType() {
        msgs.send(alice, conv, "s1", 900, text("hack"), null, Collections.<Long>emptyList());
    }

    @Test(expected = BizException.class)
    public void emptyTextRejected() {
        text(alice, "e", "   ");
    }

    @Test
    public void recallOwnMessageWithinWindow() {
        text(alice, "c1", "oops");
        assertEquals(1, msgs.recall(alice, conv, 1).msg.status.intValue());
    }

    @Test(expected = BizException.class)
    public void cannotRecallOthersMessage() {
        text(alice, "c1", "x");
        msgs.recall(bob, conv, 1);
    }

    @Test(expected = BizException.class)
    public void cannotRecallAfterWindow() {
        text(alice, "c1", "x");
        db.write(s -> {
            try (PreparedStatement ps = s.getConnection().prepareStatement("UPDATE message SET created_at = 1")) {
                ps.executeUpdate();
            } catch (Exception e) { throw new RuntimeException(e); }
            return null;
        });
        msgs.recall(alice, conv, 1);
    }

    @Test
    public void systemMessageGetsSeq() {
        long gid = chat.createGroup(alice, "g", Collections.singletonList(bob));
        MessageService.SendResult r = msgs.sendSystem(gid, "welcome");
        assertEquals(900, r.msg.type.intValue());
        assertTrue(r.msg.seq >= 1);
    }

    @Test
    public void syncReturnsMessagesAfterSeq() {
        text(alice, "c1", "1"); text(alice, "c2", "2"); text(alice, "c3", "3");
        assertEquals(2, msgs.sync(bob, conv, 1).msgs.size());
    }

    @Test(expected = BizException.class)
    public void nonMemberCannotReadHistory() {
        msgs.history(carol, conv, 0, 20);
    }
}
