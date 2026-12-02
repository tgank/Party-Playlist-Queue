#!/bin/sh
set -eu
cd "$(dirname "$0")"
mvn clean verify
node tests/room.test.cjs
node tests/room-socket.test.cjs
