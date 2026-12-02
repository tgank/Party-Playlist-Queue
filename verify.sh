#!/bin/sh
# Run from the extracted Queue_Voting_Engine folder, using JDK 17.
set -eu
cd "$(dirname "$0")"
mkdir -p build
javac --release 17 -Xlint:all -d build $(find src/main/java/com/partyqueue/queue -name "*.java" ! -name QueueHttpHandler.java) tests/*.java
java -cp build com.partyqueue.queue.QueueRankingTest
if command -v node >/dev/null 2>&1; then
  node --check src/main/webapp/js/room.js
  node tests/room.test.cjs
  node tests/room-socket.test.cjs
fi
# integration/QueueHttpHandler.java requires the group's Gson/Jakarta dependencies;
# compile it in that project. MySQL integration requires a configured test database.
