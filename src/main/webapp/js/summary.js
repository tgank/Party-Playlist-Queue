
// Set to false when the real summary endpoint is ready.
const USE_MOCK_DATA = true;

const mockSummary = {
    roomId: 12,
    roomCode: "ABC123",
    roomClosed: true,

    roomStats: {
        songsPlayed: 14,
        playbackMinutes: 52,
        participants: 12,
        upvotes: 37
    },

    personalStats: {
        songsHeard: 10,
        minutesListened: 38,
        songsAdded: 2,
        upvotes: 9,
        topArtist: "The Killers"
    },

    topSongs: [
        { title: "Mr. Brightside", artist: "The Killers", votes: 8 },
        { title: "Crazy in Love", artist: "Beyonce", votes: 7 }
    ],

    topQueuers: [
        { displayName: "Alex", songsAdded: 5 },
        { displayName: "Sam", songsAdded: 4 }
    ],

    addedSongs: [
        { title: "Mr. Brightside", artist: "The Killers" },
        { title: "Somebody Told Me", artist: "The Killers" }
    ],

    remainingQueue: [
        { title: "Yellow", artist: "Coldplay", votes: 2 }
    ],

    statisticsSaved: true
};


// Retrieve and validate the room ID from the URL
function getRoomId() {
    const params = new URLSearchParams(window.location.search);
    const roomId = params.get("roomId");

    if (!roomId || !/^[1-9]\d*$/.test(roomId)) {
        throw new Error("Missing or invalid room ID.");
    }

    return roomId;
}


// Retrieve summary data from the backend
async function fetchSummary(roomId) {
    const result = await UpNext.apiRequest(
        `rooms/${roomId}/summary`
    );

    return result.data;
}


// Update the text content of an HTML element
function setText(id, value) {
    document.getElementById(id).textContent = value ?? "—";
}


// Display overall room statistics
function renderRoomStats(stats) {
    setText("room-songs-played", stats.songsPlayed);
    setText("room-playback-minutes", stats.playbackMinutes);
    setText("room-participants", stats.participants);
    setText("room-votes", stats.upvotes);
}


// Display participant-specific statistics
function renderPersonalStats(stats) {
    setText("personal-songs-played", stats.songsHeard);
    setText("personal-minutes-listened", stats.minutesListened);
    setText("personal-songs-added", stats.songsAdded);
    setText("personal-votes", stats.upvotes);
    setText("personal-top-artist", stats.topArtist);
}


// Reusable function for rendering dynamic lists
// formatItem converts each object into a name and value for display
function renderList(listId, emptyId, items, formatItem, ranked = false) {
    const list = document.getElementById(listId);
    const emptyMessage = document.getElementById(emptyId);

    if (!Array.isArray(items)) {
        throw new Error("Missing or invalid list data: " + listId);
    }

    // Clear any existing list items
    list.replaceChildren();

    // Show the empty message only if there are no items
    emptyMessage.hidden = items.length !== 0;

    items.forEach((item, index) => {
        const li = document.createElement("li");
        const formatted = formatItem(item);

        // Add a numerical rank if requested
        if (ranked) {
            const rank = document.createElement("span");
            rank.className = "rank";
            rank.textContent = index + 1;
            li.appendChild(rank);
        }

        const name = document.createElement("span");
        name.className = "item-name";
        name.textContent = formatted.name ?? "—";
        li.appendChild(name);

        const value = document.createElement("span");
        value.className = "item-value";
        value.textContent = formatted.value ?? "—";
        li.appendChild(value);

        list.appendChild(li);
    });
}


// Display remaining songs only when the room has closed
function renderRemainingQueue(roomClosed, remainingQueue) {
    const section = document.getElementById("remaining-queue");

    section.hidden = true;

    if (!roomClosed) {
        return;
    }

    renderList(
        "remaining-queue-list",
        "remaining-queue-empty",
        remainingQueue,
        song => ({
            name: song.title,
            value: `${song.votes} votes`
        }),
        true
    );

    section.hidden = false;
}


// Display participant identity and statistics persistence status
function renderAccountStatus(session, isGuest, statisticsSaved) {
    const message = document.getElementById("history-message");

    const name = session?.displayName ??
        (isGuest ? "Guest" : "Registered user");

    setText(
        "account-status",
        USE_MOCK_DATA ? `Preview: ${name}` : name
    );

    if (USE_MOCK_DATA) {
        UpNext.showMessage(
            message,
            "Preview only. No statistics have been saved.",
            "info"
        );

    } else if (isGuest) {
        UpNext.showMessage(
            message,
            "Guest statistics are not permanently saved.",
            "info"
        );

    } else if (statisticsSaved === true) {
        UpNext.showMessage(
            message,
            "Your statistics have been saved to your account.",
            "success"
        );

    } else {
        UpNext.showMessage(
            message,
            "Statistics have not been confirmed as saved.",
            "warning"
        );
    }
}


// Coordinate the rendering of all summary sections
function renderSummary(data, session, isGuest) {
    setText("summary-title", `Room ${data.roomCode} summary`);

    setText(
        "summary-description",
        data.roomClosed
            ? "A look back at the room after it ended."
            : "A look back at your time in the room."
    );

    // Display room-wide totals for closed rooms
    const roomTotals = document.getElementById("room-totals");

    roomTotals.hidden = true;

    if (data.roomClosed && data.roomStats) {
        renderRoomStats(data.roomStats);
        roomTotals.hidden = false;
    }

    // Display personal statistics
    renderPersonalStats(data.personalStats);

    // Display top voted songs
    renderList(
        "top-songs-list",
        "top-songs-empty",
        data.topSongs,
        song => ({
            name: song.title,
            value: `${song.votes} votes`
        }),
        true
    );

    // Display top queuers
    renderList(
        "top-queuers-list",
        "top-queuers-empty",
        data.topQueuers,
        person => ({
            name: person.displayName,
            value: `${person.songsAdded} songs`
        }),
        true
    );

    // Display personally added songs
    renderList(
        "added-songs-list",
        "added-songs-empty",
        data.addedSongs,
        song => ({
            name: song.title,
            value: song.artist
        })
    );

    // Display the remaining queue if the room is closed
    renderRemainingQueue(data.roomClosed, data.remainingQueue);

    // Display account and persistence information
    renderAccountStatus(session, isGuest, data.statisticsSaved);

    // Reveal the populated summary content
    document.getElementById("summary-content").hidden = false;
}


// Initialize the summary page
async function initSummary() {
    const loading = document.getElementById("loading-message");
    const message = document.getElementById("summary-message");

    loading.hidden = false;

    UpNext.clearMessage(message);

    document.getElementById("summary-content").hidden = true;
    document.getElementById("room-totals").hidden = true;

    try {
        if (USE_MOCK_DATA) {
            // Preview without HTTP requests or authentication
            renderSummary(
                mockSummary,
                { displayName: "Alex" },
                false
            );

        } else {
            // Retrieve room ID and current participant identity
            const roomId = getRoomId();
            const session = await UpNext.refreshSession();

            if (!session) {
                throw new Error(
                    "Log in or enter as a guest to view your summary."
                );
            }

            // Retrieve and display actual summary data
            const data = await fetchSummary(roomId);

            renderSummary(data, session, UpNext.isGuest());
        }

    } catch (error) {
        document.getElementById("room-totals").hidden = true;
        document.getElementById("summary-content").hidden = true;

        UpNext.showMessage(
            message,
            error.message || "Unable to load summary.",
            "error"
        );

    } finally {
        // Hide loading message regardless of success or failure
        loading.hidden = true;
    }
}


// Execute after the HTML document has been parsed
initSummary();
