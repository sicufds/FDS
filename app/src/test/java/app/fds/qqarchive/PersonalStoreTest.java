package app.fds.qqarchive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PersonalStoreTest {
    private final PersonalChannel.Chat room = new PersonalChannel.Chat(PersonalChannel.Kind.DIRECT, "200", "P");

    private JSONObject row(String sender, long sentAt, PersonalChannel.Right path) throws Exception {
        PersonalChannel.Event event = new PersonalChannel.Event("100", room, "42", sender, "P", "hello", sentAt);
        return new JSONObject(event.json("session", room, path, 100000L));
    }

    @Test public void revocationStopsBeforeDiskOrKeyAccess() {
        assertThrows(SecurityException.class,
            () -> new PersonalStore(null, "100", room, new AtomicBoolean(false)));
    }

    @Test public void historyDoesNotDisplaceNewerOwnerMessages() throws Exception {
        List<PersonalStore.Ref> index = new ArrayList<>();
        index.add(new PersonalStore.Ref(3, row("200", 100L, PersonalChannel.Right.HISTORY)));
        index.add(new PersonalStore.Ref(1, row("200", 300L, PersonalChannel.Right.LIVE)));
        index.add(new PersonalStore.Ref(2, row("100", 300L, PersonalChannel.Right.LIVE)));
        Collections.sort(index, PersonalStore.Ref.NEWEST);
        assertEquals(2L, index.get(0).id);
        assertTrue(index.get(0).own);
        assertEquals(1L, index.get(1).id);
        assertFalse(index.get(1).own);
        assertEquals(3L, index.get(2).id);
    }

    @Test public void unknownSourceTimeAndDirectionCannotEnterTheIndex() throws Exception {
        JSONObject base = row("200", 100L, PersonalChannel.Right.LIVE);
        assertThrows(java.io.IOException.class,
            () -> new PersonalStore.Ref(1, new JSONObject(base.toString()).put("source", "import")));
        assertThrows(java.io.IOException.class,
            () -> new PersonalStore.Ref(1, new JSONObject(base.toString()).put("time", 0)));
        assertThrows(java.io.IOException.class,
            () -> new PersonalStore.Ref(1, new JSONObject(base.toString()).put("direction", "unknown")));
    }
}
