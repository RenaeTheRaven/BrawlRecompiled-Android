#!/usr/bin/env bash
# Requires the Linux engine's configured xxHash build and clang++.
set -eu
cd "$(dirname "$0")/.."
set -e
cd wiicompiled/runtime
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export XDG_DATA_HOME="$tmp" BRAWL_ONLINE_SERVER=""
clang++ -std=c++20 -O1 -pthread -ffunction-sections -fdata-sections -Wl,--gc-sections -Iinclude -Isrc -Ithird_party/toml11 -I../linux-build/_deps/xxhash-src tests/lan_ports_tests.cpp src/netplay/net_socket.cpp ../linux-build/_deps/xxhash-build/libxxhash.a -o "$tmp/test"
timeout 30 "$tmp/test"
