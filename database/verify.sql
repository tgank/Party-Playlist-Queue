-- Read-only deployment inspection; review every result before claiming readiness.
USE PartyMusicQueue;
SELECT VERSION() AS mysql_version, @@session.time_zone AS session_time_zone;
SELECT table_name FROM information_schema.tables
 WHERE table_schema = DATABASE() ORDER BY table_name;
-- Expected: 8 tables, 11 CHECK constraints, 14 foreign keys. See SHOW CREATE for definitions.
SELECT constraint_type, COUNT(*) AS constraint_count
 FROM information_schema.table_constraints WHERE constraint_schema = DATABASE()
 GROUP BY constraint_type;
SELECT COUNT(*) AS duplicate_user_votes FROM
 (SELECT queue_id, user_id FROM votes WHERE user_id IS NOT NULL
  GROUP BY queue_id, user_id HAVING COUNT(*) > 1) AS violations;
SELECT COUNT(*) AS duplicate_guest_votes FROM
 (SELECT queue_id, guest_id FROM votes WHERE guest_id IS NOT NULL
  GROUP BY queue_id, guest_id HAVING COUNT(*) > 1) AS violations;
SELECT COUNT(*) AS duplicate_waiting_songs FROM
 (SELECT room_id, song_id FROM queue_entries WHERE playback_status = 'QUEUED'
  GROUP BY room_id, song_id HAVING COUNT(*) > 1) AS violations;
SELECT COUNT(*) AS multiple_playing_songs FROM
 (SELECT room_id FROM queue_entries WHERE playback_status = 'PLAYING'
  GROUP BY room_id HAVING COUNT(*) > 1) AS violations;
-- These service-level rules are not enforced by row CHECK constraints.
SELECT COUNT(*) AS self_votes FROM votes v JOIN queue_entries q USING(queue_id)
 WHERE v.user_id = q.added_by_user_id OR v.guest_id = q.added_by_guest_id;
