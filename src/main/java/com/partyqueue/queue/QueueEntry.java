package com.partyqueue.queue;

import java.time.Instant;

/** Database snapshot. Do not serialize directly: use QueueService.EntryView. */
public record QueueEntry(int queueId, int songId, String spotifyUri, String title,
        String artist, String albumArtUrl, int durationMs, Participant addedBy,
        String addedByName, Instant addedAt, String playbackStatus,
        int voteCount, boolean viewerUpvoted) { }
