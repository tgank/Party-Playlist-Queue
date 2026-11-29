/*
 * Section 3 - Spotify search bar & results (room.html)
 *
 * Usage, inside room.js once you know the roomId:
 *
 *   initSongSearch({
 *     roomId: roomId,
 *     getCsrfToken: getCsrfToken,          // same function Leen's HostControls.init gets
 *     // optional: Ruth's add function instead of the default fetch below.
 *     // It must resolve to the HTTP status (201 added, 200 duplicate = upvote).
 *     addSong: (track) => addSongToQueue(track.spotifyTrackId)
 *   });
 *
 * The default Add request is POST api/rooms/{roomId}/queue {"spotifyTrackId": ...}
 * from the Week 4 API table. That route is Ruth's (PROPOSED, not built yet).
 *
 * Needs the HTML block from room-search-snippet.html.
 * All text is inserted with textContent (never innerHTML), so a song titled
 * "<script>" can't run code in other people's browsers.
 */
(function () {
  'use strict';

  var MAX_RESULTS = 10;   // Black Box test 18
  var NO_RESULTS = 'No songs found. Try a different search.';   // Black Box test 19 (exact text)

  /** 215000 -> "3:35" */
  function formatDuration(ms) {
    var totalSeconds = Math.max(0, Math.round((ms || 0) / 1000));
    var minutes = Math.floor(totalSeconds / 60);
    var seconds = totalSeconds % 60;
    return minutes + ':' + (seconds < 10 ? '0' : '') + seconds;
  }

  /** Default "Add" action: POST /api/rooms/{roomId}/queue {spotifyTrackId}. Returns the HTTP status. */
  function defaultAddSong(roomId, getCsrfToken, track) {
    return fetch('api/rooms/' + encodeURIComponent(roomId) + '/queue', {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        'Content-Type': 'application/json',
        'X-CSRF-Token': getCsrfToken ? getCsrfToken() : ''   // Kenzie's requireCsrf checks this
      },
      body: JSON.stringify({ spotifyTrackId: track.spotifyTrackId })
    }).then(function (res) {
      if (res.ok) return res.status;               // 201 new entry, 200 duplicate counted as upvote
      return res.json().catch(function () { return {}; }).then(function (body) {
        throw new Error(body.message || 'Couldn’t add that song.');
      });
    });
  }

  function initSongSearch(options) {
    var roomId = options.roomId;
    var addSong = options.addSong || function (track) {
      return defaultAddSong(roomId, options.getCsrfToken, track);
    };

    var form = document.getElementById('song-search-form');
    var input = document.getElementById('song-search-input');
    var list = document.getElementById('song-search-results');
    var status = document.getElementById('song-search-status');
    if (!form || !input || !list || !status) {
      console.warn('initSongSearch: search HTML not found on this page');
      return;
    }

    var latestRequest = 0;   // ignore slow responses from older searches

    function showStatus(text) {
      status.textContent = text;
      status.hidden = !text;
    }

    function clearResults() {
      while (list.firstChild) list.removeChild(list.firstChild);
    }

    function renderResults(results) {
      clearResults();
      if (!results || results.length === 0) {
        showStatus(NO_RESULTS);
        return;
      }
      showStatus('');
      results.slice(0, MAX_RESULTS).forEach(function (track) {
        list.appendChild(buildRow(track));
      });
    }

    function buildRow(track) {
      var li = document.createElement('li');
      li.className = 'search-result';

      var img = document.createElement('img');
      img.className = 'search-result-art';
      img.width = 56;
      img.height = 56;
      img.alt = '';                       // decorative: title + artist are right next to it
      if (track.albumArtUrl) img.src = track.albumArtUrl;
      li.appendChild(img);

      var text = document.createElement('div');
      text.className = 'search-result-text';
      var title = document.createElement('span');
      title.className = 'search-result-title';
      title.textContent = track.title;
      var artist = document.createElement('span');
      artist.className = 'search-result-artist';
      artist.textContent = track.artist;
      text.appendChild(title);
      text.appendChild(artist);
      li.appendChild(text);

      var length = document.createElement('span');
      length.className = 'search-result-length';
      length.textContent = formatDuration(track.durationMs);
      li.appendChild(length);

      var button = document.createElement('button');
      button.type = 'button';
      button.className = 'button button-primary search-result-add';
      button.textContent = 'Add';
      button.setAttribute('aria-label', 'Add ' + track.title + ' by ' + track.artist + ' to the queue');
      button.addEventListener('click', function () { onAdd(button, track); });
      li.appendChild(button);

      return li;
    }

    function onAdd(button, track) {
      button.disabled = true;
      Promise.resolve(addSong(track)).then(function (httpStatus) {
        // 200 means the song was already queued, so it counted as an upvote (Tech Spec)
        button.textContent = httpStatus === 200 ? 'Upvoted' : 'Added';
        showStatus(httpStatus === 200
          ? track.title + ' is already in the queue, so it counted as an upvote.'
          : track.title + ' was added to the queue.');
      }).catch(function (err) {
        button.disabled = false;
        showStatus(err && err.message ? err.message : 'Couldn’t add that song.');
      }).finally(function () {
        button.focus();                  // keep keyboard focus on the control (accessibility spec)
      });
    }

    form.addEventListener('submit', function (event) {
      event.preventDefault();
      var q = input.value.trim();
      if (!q) {
        showStatus('Enter a song title or artist to search.');
        clearResults();
        return;
      }
      var requestId = ++latestRequest;
      showStatus('Searching…');
      fetch('api/rooms/' + encodeURIComponent(roomId) + '/songs?q=' + encodeURIComponent(q), {
        credentials: 'same-origin'
      }).then(function (res) {
        return res.json().catch(function () { return {}; }).then(function (body) {
          return { ok: res.ok, body: body };
        });
      }).then(function (r) {
        if (requestId !== latestRequest) return;      // a newer search already started
        if (r.ok) {
          renderResults(r.body.results);
        } else {
          clearResults();
          showStatus(r.body.message || 'Search isn’t working right now. Try again.');
        }
      }).catch(function () {
        if (requestId !== latestRequest) return;
        clearResults();
        showStatus('Couldn’t reach the server. Check your connection and try again.');
      });
    });
  }

  // Expose for room.js (and for tests)
  window.initSongSearch = initSongSearch;
  window.formatDuration = formatDuration;
})();
