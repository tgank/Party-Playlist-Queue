#!/usr/bin/env python3
"""Real MySQL constraint tests; each case uses a transaction that is rolled back.
Run against an isolated instance AFTER loading database/schema.sql:
  MYSQL_TEST_SOCKET=/path/to/test.sock python3 tests/schema_test.py
No default socket is used, to avoid accidentally targeting a personal database.
"""
import os
import subprocess
import unittest
import uuid

SOCKET = os.environ.get('MYSQL_TEST_SOCKET')
MYSQL = os.environ.get('MYSQL_TEST_CLIENT', 'mysql')
USER = os.environ.get('MYSQL_TEST_USER', 'root')

@unittest.skipUnless(SOCKET, 'Set MYSQL_TEST_SOCKET to an isolated MySQL instance')
class SchemaTests(unittest.TestCase):
    def execute(self, sql, error=None):
        tag = uuid.uuid4().hex[:12]
        fixtures = f"""
SET time_zone = '+00:00';
START TRANSACTION;
INSERT INTO users(username,password_hash) VALUES ('test_{tag}',REPEAT('x',60));
SET @u = LAST_INSERT_ID();
INSERT INTO users(username,password_hash) VALUES ('other_{tag}',REPEAT('y',60));
SET @other = LAST_INSERT_ID();
INSERT INTO guest_sessions(guest_id,display_name) VALUES ('g_{tag}','Guest');
SET @g = 'g_{tag}';
INSERT INTO rooms(room_code,host_user_id) VALUES ('Aa12bC',@u);
SET @r = LAST_INSERT_ID();
INSERT INTO songs(spotify_uri,title,artist,duration_ms) VALUES ('spotify:track:{tag}','Song','Artist',180000);
SET @s = LAST_INSERT_ID();
INSERT INTO queue_entries(room_id,song_id,added_by_user_id) VALUES (@r,@s,@u);
SET @q = LAST_INSERT_ID();
"""
        result = subprocess.run([MYSQL, '--no-defaults', '--protocol=SOCKET', '--socket='+SOCKET,
                                 '--user='+USER, '--batch', '--skip-column-names', 'PartyMusicQueue'],
                                input=fixtures+sql+'\nROLLBACK;\n', text=True, capture_output=True)
        if error:
            self.assertNotEqual(0, result.returncode, 'Statement unexpectedly succeeded')
            self.assertIn('ERROR '+str(error), result.stderr)
        else:
            self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout.strip()

    def test_duplicate_user_vote_rejected(self):
        self.execute('INSERT INTO votes(queue_id,user_id) VALUES (@q,@other); INSERT INTO votes(queue_id,user_id) VALUES (@q,@other);',1062)
    def test_duplicate_guest_vote_rejected(self):
        self.execute('INSERT INTO votes(queue_id,guest_id) VALUES (@q,@g); INSERT INTO votes(queue_id,guest_id) VALUES (@q,@g);',1062)
    def test_mixed_vote_identity_rejected(self):
        self.execute('INSERT INTO votes(queue_id,user_id,guest_id) VALUES (@q,@other,@g);',3819)
    def test_missing_vote_identity_rejected(self):
        self.execute('INSERT INTO votes(queue_id) VALUES (@q);',3819)
    def test_duplicate_waiting_song_rejected(self):
        self.execute('INSERT INTO queue_entries(room_id,song_id,added_by_guest_id) VALUES (@r,@s,@g);',1062)
    def test_played_song_can_be_added_again(self):
        result=self.execute("UPDATE queue_entries SET playback_status='PLAYED' WHERE queue_id=@q; INSERT INTO queue_entries(room_id,song_id,added_by_guest_id) VALUES (@r,@s,@g); SELECT COUNT(*) FROM queue_entries WHERE room_id=@r;")
        self.assertEqual('2',result)
    def test_only_one_playing_song_per_room(self):
        self.execute("UPDATE queue_entries SET playback_status='PLAYING' WHERE queue_id=@q; INSERT INTO queue_entries(room_id,song_id,added_by_guest_id,playback_status) VALUES (@r,@s,@g,'PLAYING');",1062)
    def test_hostless_pause_preserves_queue(self):
        result=self.execute("UPDATE rooms SET host_user_id=NULL,status='PAUSED_NO_HOST',paused_at=UTC_TIMESTAMP(3) WHERE room_id=@r; SELECT COUNT(*) FROM queue_entries WHERE room_id=@r;")
        self.assertEqual('1',result)
    def test_active_room_requires_host(self):
        self.execute('UPDATE rooms SET host_user_id=NULL WHERE room_id=@r;',3819)
    def test_join_codes_are_case_sensitive(self):
        self.assertEqual('2', self.execute("INSERT INTO rooms(room_code,host_user_id) VALUES ('aa12bc',@other); SELECT COUNT(*) FROM rooms WHERE room_id IN (@r,LAST_INSERT_ID());"))
    def test_invalid_join_code_rejected(self):
        self.execute("INSERT INTO rooms(room_code,host_user_id) VALUES ('BAD!',@u);",3819)
    def test_invalid_max_wait_rejected(self):
        self.execute('UPDATE rooms SET max_wait_time_minutes=0 WHERE room_id=@r;',3819)
    def test_leave_retains_authorship_and_membership_history(self):
        result=self.execute('INSERT INTO room_memberships(room_id,user_id) VALUES (@r,@u); UPDATE room_memberships SET left_at=UTC_TIMESTAMP(3) WHERE room_id=@r AND user_id=@u; SELECT COUNT(*) FROM queue_entries q JOIN room_memberships m ON m.room_id=q.room_id AND m.user_id=q.added_by_user_id WHERE q.queue_id=@q AND m.left_at IS NOT NULL;')
        self.assertEqual('1',result)
    def test_delete_author_restricted(self):
        self.execute('INSERT INTO queue_entries(room_id,song_id,added_by_user_id,playback_status) VALUES (@r,@s,@other,\'PLAYED\'); DELETE FROM users WHERE user_id=@other;',1451)
    def test_duplicate_membership_rejected(self):
        self.execute('INSERT INTO room_memberships(room_id,guest_id) VALUES (@r,@g); INSERT INTO room_memberships(room_id,guest_id) VALUES (@r,@g);',1062)
    def test_unknown_queue_status_rejected(self):
        self.execute("UPDATE queue_entries SET playback_status='WAITING' WHERE queue_id=@q;",3819)
    def test_negative_statistics_rejected(self):
        self.execute('INSERT INTO user_stats(user_id,room_id,total_songs_listened) VALUES (@u,@r,-1);',3819)
    def test_foreign_key_rejects_missing_song(self):
        self.execute('INSERT INTO queue_entries(room_id,song_id,added_by_user_id) VALUES (@r,-1,@u);',1452)
    def test_transaction_rolls_back_related_writes(self):
        self.assertEqual('0',self.execute('ROLLBACK; SELECT COUNT(*) FROM users WHERE user_id=@u;'))

if __name__ == '__main__':
    unittest.main(verbosity=2)
