package com.partyqueue.queue;

import java.time.*;
import java.util.*;

/** No JUnit dependency needed for these focused checks. Throws on any failure. */
public final class QueueRankingTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static int checks;
    private static QueueEntry entry(int id, long seconds, int votes, String status) {
        return new QueueEntry(id, id, "spotify:track:" + id, "Song", "Artist", null,
                180000, Participant.user(1), "Alice", NOW.minusSeconds(seconds), status, votes, false);
    }
    private static void order(String name, int maxWait, List<QueueEntry> entries, int... expected) {
        int[] actual = QueueService.rankQueue(entries, NOW, maxWait).stream()
                .mapToInt(r -> r.entry().queueId()).toArray();
        if (!Arrays.equals(actual, expected)) throw new AssertionError(name + ": " + Arrays.toString(actual));
        checks++;
    }
    @org.junit.jupiter.api.Test
    void rankingCases() { main(new String[0]); }

    public static void main(String[] args) {
        order("empty", 20, List.of());
        order("votes first", 20, List.of(entry(1, 0, 1, "QUEUED"), entry(2, 0, 2, "QUEUED")), 2, 1);
        order("aging crosses five minutes", 20,
                List.of(entry(1, 300, 0, "QUEUED"), entry(2, 299, 0, "QUEUED")), 1, 2);
        var points = QueueService.rankQueue(List.of(entry(1, 299, 0, "QUEUED"), entry(2, 300, 0, "QUEUED")), NOW, 20);
        if (points.get(0).score() != 1 || points.get(1).score() != 0) throw new AssertionError("floor boundaries");
        checks++;
        order("overdue overrides votes at exact limit", 20,
                List.of(entry(1, 1200, 0, "QUEUED"), entry(2, 1199, 999, "QUEUED")), 1, 2);
        order("overdue FIFO even with votes", 20,
                List.of(entry(2, 1300, 100, "QUEUED"), entry(1, 1400, 0, "QUEUED")), 1, 2);
        order("score ties use oldest", 20,
                List.of(entry(2, 30, 1, "QUEUED"), entry(1, 300, 0, "QUEUED")), 1, 2);
        order("exact time ties use ID", 20,
                List.of(entry(2, 0, 0, "QUEUED"), entry(1, 0, 0, "QUEUED")), 1, 2);
        order("custom max wait", 1,
                List.of(entry(2, 0, 999, "QUEUED"), entry(1, 60, 0, "QUEUED")), 1, 2);
        order("exclude current and history", 20,
                List.of(entry(1, 5000, 50, "PLAYING"), entry(2, 0, 0, "QUEUED"), entry(3, 6000, 2, "PLAYED")), 2);
        var future = QueueService.rankQueue(List.of(entry(1, -600, 0, "QUEUED")), NOW, 20).get(0);
        if (future.score() != 0 || future.overdue()) throw new AssertionError("future timestamp");
        checks++;
        List<QueueEntry> original = new ArrayList<>(List.of(entry(2, 0, 0, "QUEUED"), entry(1, 0, 5, "QUEUED")));
        QueueService.rankQueue(original, NOW, 20);
        if (original.get(0).queueId() != 2) throw new AssertionError("input was mutated");
        checks++;
        try { QueueService.rankQueue(original, NOW, 0); throw new AssertionError("bad max wait accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
        try { new Participant(1, "guest"); throw new AssertionError("two identities accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
        if (Participant.user(1).equals(Participant.guest("1"))) throw new AssertionError("identity collision");
        checks++;
        System.out.println("PASS: " + checks + " ranking and identity checks");
    }
}
