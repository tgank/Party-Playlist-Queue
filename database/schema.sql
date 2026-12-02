-- New installations only. MySQL >= 8.0.16 (enforced CHECK constraints).
-- No DROP statements; a second run deliberately fails rather than hiding schema drift.
CREATE DATABASE IF NOT EXISTS PartyMusicQueue CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE PartyMusicQueue;
SET time_zone = '+00:00';

CREATE TABLE users (
    user_id INT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    password_hash CHAR(60) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    spotify_access_token TEXT NULL,
    spotify_refresh_token TEXT NULL,
    token_expires_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB;

CREATE TABLE guest_sessions (
    guest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    display_name VARCHAR(50) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB;

CREATE TABLE rooms (
    room_id INT AUTO_INCREMENT PRIMARY KEY,
    room_code VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    host_user_id INT NULL,
    backup_host_user_id INT NULL,
    max_wait_time_minutes INT NOT NULL DEFAULT 20,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    paused_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_active_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    closed_at DATETIME(3) NULL,
    state_version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (host_user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    FOREIGN KEY (backup_host_user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    CHECK (room_code REGEXP '^[A-Za-z0-9]{6}$'),
    CHECK (max_wait_time_minutes > 0),
    CHECK (state_version >= 0),
    CHECK ((status = 'ACTIVE' AND is_active = TRUE AND host_user_id IS NOT NULL)
        OR (status = 'PAUSED_NO_HOST' AND is_active = TRUE AND host_user_id IS NULL AND paused_at IS NOT NULL)
        OR (status = 'CLOSED' AND is_active = FALSE AND closed_at IS NOT NULL)),
    INDEX idx_rooms_expiry (is_active, last_active_at)
) ENGINE=InnoDB;

CREATE TABLE room_memberships (
    membership_id INT AUTO_INCREMENT PRIMARY KEY,
    room_id INT NOT NULL,
    user_id INT NULL,
    guest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    joined_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    left_at DATETIME(3) NULL,
    FOREIGN KEY (room_id) REFERENCES rooms(room_id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    FOREIGN KEY (guest_id) REFERENCES guest_sessions(guest_id) ON DELETE RESTRICT,
    UNIQUE (room_id, user_id),
    UNIQUE (room_id, guest_id),
    CHECK ((user_id IS NOT NULL AND guest_id IS NULL) OR (user_id IS NULL AND guest_id IS NOT NULL)),
    CHECK (left_at IS NULL OR left_at >= joined_at)
) ENGINE=InnoDB;

CREATE TABLE songs (
    song_id INT AUTO_INCREMENT PRIMARY KEY,
    spotify_uri VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    title VARCHAR(255) NOT NULL,
    artist VARCHAR(255) NOT NULL,
    album_art_url VARCHAR(512) NULL,
    duration_ms INT NOT NULL,
    CHECK (duration_ms > 0)
) ENGINE=InnoDB;

CREATE TABLE queue_entries (
    queue_id INT AUTO_INCREMENT PRIMARY KEY,
    room_id INT NOT NULL,
    song_id INT NOT NULL,
    added_by_user_id INT NULL,
    added_by_guest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    added_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    host_position INT UNSIGNED NULL,
    playback_status VARCHAR(10) NOT NULL DEFAULT 'QUEUED',
    playback_started_at DATETIME(3) NULL,
    playback_ended_at DATETIME(3) NULL,
    queued_song_id INT GENERATED ALWAYS AS (CASE WHEN playback_status = 'QUEUED' THEN song_id ELSE NULL END) STORED,
    playing_slot TINYINT GENERATED ALWAYS AS (CASE WHEN playback_status = 'PLAYING' THEN 1 ELSE NULL END) STORED,
    FOREIGN KEY (room_id) REFERENCES rooms(room_id) ON DELETE CASCADE,
    FOREIGN KEY (song_id) REFERENCES songs(song_id) ON DELETE RESTRICT,
    FOREIGN KEY (added_by_user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    FOREIGN KEY (added_by_guest_id) REFERENCES guest_sessions(guest_id) ON DELETE RESTRICT,
    UNIQUE (room_id, queued_song_id),
    UNIQUE (room_id, playing_slot),
    CHECK ((added_by_user_id IS NOT NULL AND added_by_guest_id IS NULL) OR (added_by_user_id IS NULL AND added_by_guest_id IS NOT NULL)),
    CHECK (playback_status IN ('QUEUED', 'PLAYING', 'PLAYED', 'SKIPPED', 'REMOVED')),
    INDEX idx_queue_room_status_time (room_id, playback_status, added_at)
) ENGINE=InnoDB;

CREATE TABLE votes (
    vote_id INT AUTO_INCREMENT PRIMARY KEY,
    queue_id INT NOT NULL,
    user_id INT NULL,
    guest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    voted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (queue_id) REFERENCES queue_entries(queue_id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    FOREIGN KEY (guest_id) REFERENCES guest_sessions(guest_id) ON DELETE RESTRICT,
    UNIQUE (queue_id, user_id),
    UNIQUE (queue_id, guest_id),
    CHECK ((user_id IS NOT NULL AND guest_id IS NULL) OR (user_id IS NULL AND guest_id IS NOT NULL))
) ENGINE=InnoDB;

CREATE TABLE user_stats (
    stat_id INT AUTO_INCREMENT PRIMARY KEY,
    user_id INT NOT NULL,
    room_id INT NOT NULL,
    total_songs_listened INT NOT NULL DEFAULT 0,
    total_minutes_listened INT NOT NULL DEFAULT 0,
    songs_queued_count INT NOT NULL DEFAULT 0,
    session_ended_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT,
    FOREIGN KEY (room_id) REFERENCES rooms(room_id) ON DELETE CASCADE,
    UNIQUE (user_id, room_id),
    CHECK (total_songs_listened >= 0 AND total_minutes_listened >= 0 AND songs_queued_count >= 0)
) ENGINE=InnoDB;
