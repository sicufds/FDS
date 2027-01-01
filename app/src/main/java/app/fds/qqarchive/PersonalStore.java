package app.fds.qqarchive;

import android.content.Context;
import android.database.Cursor;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * One consented account/room per handle. The owner of the handle verifies the
 * source identity before submitting each page. All calls run on a serial worker.
 */
public final class PersonalStore implements AutoCloseable {
    private static final String ORIGIN = "personal.v1";
    private static final Set<String> ACTIVE = Collections.synchronizedSet(new HashSet<>());
    private static final int LIMIT = 40;
    private final String partition;
    private final ArchiveDb archive;
    private final Input input;
    private final PersonalChannel channel;
    private final List<Ref> order = new ArrayList<>();
    private long indexedThrough;
    private boolean closed;

    public PersonalStore(Context ctx, String account, PersonalChannel.Chat room,
                         AtomicBoolean allowed) throws Exception {
        input = new Input(account, room, allowed);
        input.check();
        Vault directoryKey = new Vault(true, "personal-directory.v1.");
        partition = ArchiveCore.token(directoryKey.index, ORIGIN,
            account + "\0" + room.kind.name() + "\0" + room.id);
        File base = ctx.getNoBackupFilesDir();
        if (base == null) throw new IOException("Private storage unavailable");
        File folder = new File(new File(base, "qq-personal-v1"), partition);
        if (!ACTIVE.add(partition)) throw new IllegalStateException("Conversation already active");
        ArchiveDb opened = null;
        try {
            input.check();
            if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("Storage unavailable");
            opened = new ArchiveDb(folder, "personal-room.v1." + partition + ".");
            channel = new PersonalChannel(opened, ORIGIN, account, input, input);
            archive = opened;
            input.check();
        } catch (Exception failure) {
            try { if (opened != null) opened.db.close(); } finally { ACTIVE.remove(partition); }
            throw failure;
        }
    }

    private static final class Approval {
        final UUID request;
        final String text;
        final Runnable dispatch;
        PersonalChannel.Draft exact;
        boolean used;
        Approval(UUID request, String text, Runnable dispatch) {
            if (request == null || !Outgoing.safe(text) || dispatch == null)
                throw new IllegalArgumentException("Invalid approval");
            this.request = request;
            this.text = text;
            this.dispatch = dispatch;
        }
    }

    /** Offsets describe sequential local batches only, not the upstream history cursor. */
    private static final class Input implements PersonalChannel.Source, PersonalChannel.Authority {
        final String account;
        final PersonalChannel.Chat room;
        final AtomicBoolean allowed;
        List<PersonalChannel.Event> pending;
        Approval approval;
        Input(String account, PersonalChannel.Chat room, AtomicBoolean allowed) {
            if (account == null || !account.matches("[A-Za-z0-9_.:@+=/-]{1,256}") ||
                room == null || allowed == null) throw new IllegalArgumentException();
            this.account = account;
            this.room = room;
            this.allowed = allowed;
        }
        void check() {
            if (!allowed.get() || Thread.currentThread().isInterrupted())
                throw new SecurityException("Consent expired");
        }
        public String personalAccount() { check(); return account; }
        public boolean permitted(String source, String owner, PersonalChannel.Chat target,
                                 PersonalChannel.Right right) {
            return allowed.get() && ORIGIN.equals(source) && account.equals(owner) &&
                room.same(target) && (right == PersonalChannel.Right.LIVE ||
                    right == PersonalChannel.Right.HISTORY ||
                    (right == PersonalChannel.Right.SEND && approval != null));
        }
        public PersonalChannel.Page read(String owner, PersonalChannel.Chat target,
                                         PersonalChannel.Right right, long after, int maximum) {
            check();
            if (!permitted(ORIGIN, owner, target, right) || pending == null ||
                pending.size() > maximum) throw new SecurityException("Unexpected page");
            long next = pending.isEmpty() ? after : Math.addExact(after, 1L);
            return new PersonalChannel.Page(account, room, right, after, next,
                                            true, false, false, pending);
        }
        public boolean consume(PersonalChannel.Draft draft) {
            Approval a = approval;
            if (a == null || a.used || a.exact != draft || !a.request.equals(draft.request) ||
                !a.text.equals(draft.text) || !permitted(ORIGIN, draft.account, draft.chat,
                    PersonalChannel.Right.SEND)) return false;
            a.used = true;
            return true;
        }
        public PersonalChannel.Result submit(PersonalChannel.Draft draft,
                                              PersonalChannel.DispatchGuard guard) throws Exception {
            Approval a = approval;
            if (a == null || !a.used || a.exact != draft) throw new SecurityException("Approval expired");
            guard.authorize();
            a.dispatch.run();
            return PersonalChannel.Result.UNKNOWN;
        }
    }

    private void check() {
        if (closed || channel.paused()) throw new SecurityException("Archive closed");
        input.check();
    }

    public synchronized PersonalChannel.Report accept(List<PersonalChannel.Event> rows,
                                                      boolean history) throws Exception {
        check();
        if (rows == null || rows.size() > PersonalChannel.MAX_ROWS) throw new IllegalArgumentException();
        input.pending = rows;
        try {
            return channel.sync(input.room, history ? PersonalChannel.Right.HISTORY : PersonalChannel.Right.LIVE);
        } finally { input.pending = null; }
    }

    // Called only for a fresh owner confirmation of this account, room, UUID and text.
    // The host checks the live account immediately before dispatch and handles async receipts.
    synchronized PersonalChannel.Result submitApproved(UUID request, String text,
                                                         Runnable dispatch) throws Exception {
        check();
        if (input.approval != null) throw new SecurityException("Submission in progress");
        Approval a = new Approval(request, text, dispatch);
        input.approval = a;
        try {
            a.exact = channel.draft(request, input.room, text);
            return channel.submit(a.exact);
        } finally { input.approval = null; }
    }

    /** Only metadata stays in memory. Arrival order is not send order after a history import. */
    static final class Ref {
        final long id, time;
        final boolean own;
        Ref(long id, JSONObject row) throws Exception {
            this.id = id;
            time = row.getLong("time");
            own = "outgoing".equals(row.getString("direction"));
            if (!"personal_source".equals(row.getString("source")) || time <= 0 ||
                (!own && !"incoming".equals(row.getString("direction")))) throw new IOException("Invalid entry");
        }
        static final Comparator<Ref> NEWEST = Comparator.comparingLong((Ref r) -> r.time)
            .thenComparingLong(r -> r.id).reversed();
    }

    private void refresh() throws Exception {
        check();
        long high = archive.endId();
        if (high == indexedThrough) return;
        if (high < indexedThrough) throw new IOException("Archive replaced");
        List<Ref> extra = new ArrayList<>();
        long upper = high;
        while (upper > indexedThrough) {
            check();
            int limit = (int) Math.min(100L, upper - indexedThrough);
            ArchiveDb.Page page = archive.page(upper, 0, Long.MAX_VALUE, null, "", limit);
            // The archive uses keyset pagination. Map each returned row to its actual
            // SQLite ID, allowing both gaps in the sequence and short byte-limited pages.
            try (Cursor ids = archive.db.rawQuery("SELECT rowid FROM msg WHERE rowid>? AND rowid<=? " +
                    "ORDER BY rowid DESC LIMIT 100", new String[]{""+indexedThrough, ""+upper})) {
                for (JSONObject row : page.rows) {
                    if (!ids.moveToNext()) break;
                    extra.add(new Ref(ids.getLong(0), row));
                }
            }
            if (page.next >= upper) throw new IOException("Stalled archive page");
            upper = page.next;
        }
        check();
        order.addAll(extra);
        order.sort(Ref.NEWEST);
        indexedThrough = high;
    }

    public synchronized int count(boolean onlyOwner) throws Exception {
        refresh();
        if (!onlyOwner) return order.size();
        int n = 0;
        for (Ref entry : order) if (entry.own) n++;
        return n;
    }

    public List<String> recent(boolean onlyOwner) throws Exception { return recent(onlyOwner, 0); }

    public synchronized List<String> recent(boolean onlyOwner, int offset) throws Exception {
        if (offset < 0) throw new IllegalArgumentException();
        refresh();
        List<String> result = new ArrayList<>(LIMIT);
        DateTimeFormatter clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
            .withZone(ZoneId.systemDefault());
        for (Ref entry : order) {
            if (onlyOwner && !entry.own) continue;
            if (offset > 0) { offset--; continue; }
            check();
            JSONObject row = archive.page(entry.id, 0, Long.MAX_VALUE, null, "", 1).rows.get(0);
            Ref current = new Ref(entry.id, row);
            if (entry.own != current.own || entry.time != current.time) throw new IOException("Entry changed");
            String text = row.getString("text");
            if (text.codePointCount(0, text.length()) > 1200)
                text = text.substring(0, text.offsetByCodePoints(0, 1200)) + "…";
            String author = entry.own ? "我" : "来自 " + row.getString("sender");
            result.add(clock.format(Instant.ofEpochMilli(entry.time)) + "  " + author + "\n" + text);
            if (result.size() == LIMIT) break;
        }
        check();
        return result;
    }

    /** The database and its room keys are private to this partition. */
    public synchronized void erase() throws Exception {
        check();
        try { archive.erase(); } finally { close(); }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        channel.close();
        order.clear();
        try { archive.db.close(); } finally { ACTIVE.remove(partition); }
    }
}
