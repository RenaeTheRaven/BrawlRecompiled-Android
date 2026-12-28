// Exercise the actual lobby and packet handlers without a game image or graphics.
#include "netplay/netplay_lobby.cpp"
#include "netplay/netplay_session.cpp"
#include <cassert>
#include <iostream>

namespace Gecko {
std::string BuildIdentity() { return "vanilla"; }
}
namespace NetplayLobby {
void TestLobby() {
    State host, guest;
    host.roomId = 123;
    host.maxPlayers = 4;
    host.networkOnly = true;
    host.localPlayers = 2;
    host.phase = Phase::Hosting;
    guest.phase = Phase::Browsing;
    Netplay::Address addr{0x7f000001, 52130};
    auto info = RoomInfoBody(host);
    Reader discovery{info.data(), info.size()};
    MemberPacketLocked(guest, addr, kRoomInfo, host.roomId, discovery);
    assert(guest.rooms.size() == 1 && guest.rooms[0].room.shared && guest.rooms[0].room.players == 2);
    auto join = [&](uint16_t port, int count, bool shared = true) {
        Writer w;
        w.Str("guest");
        w.U32(port);
        w.Str("vanilla");
        if (shared) { w.U8(kSharedPorts); w.U8(count); }
        Reader r{w.data.data(), w.data.size()};
        HostPacketLocked(host, {0x7f000001, port}, kJoin, host.roomId, r);
    };
    join(1, 3);
    join(1, 0);
    join(1, 1, false);
    assert(host.members.empty());
    join(1, 2);
    join(1, 2);
    join(2, 1);
    assert(host.members.size() == 1 && PlayerCount(host) == 4);
    guest.hostAddress = addr;
    guest.joinRoomId = host.roomId;
    guest.networkOnly = true;
    guest.localPlayers = 2;
    guest.phase = Phase::InRoom;
    auto state = StateBody(host, host.members.front());
    Reader update{state.data(), state.size()};
    MemberPacketLocked(guest, addr, kState, host.roomId, update);
    assert(guest.localSlot == 2 && guest.roomMembers.size() == 4);
    host.plan.sessionId = 42;
    host.plan.players = 4;
    host.plan.ports.starts = 5;
    for (const auto& m : HostMembersLocked(host)) host.plan.names.push_back(m.name);
    auto start = StartBody(host, host.members.front());
    Reader begin{start.data(), start.size()};
    MemberPacketLocked(guest, addr, kStart, host.roomId, begin);
    assert(guest.phase == Phase::Starting && guest.plan.localSlot == 2 && guest.plan.ports.starts == 5);
    host.members.clear();
    join(1, 1);
    join(2, 1);
    Reader leave{nullptr, 0};
    HostPacketLocked(host, {0x7f000001, 1}, kLeave, host.roomId, leave);
    assert(host.members.size() == 1 && host.members.front().slot == 2);
    host.members.clear();
    host.networkOnly = false;
    host.localPlayers = 1;
    join(1, 2);
    assert(host.members.empty());
    join(1, 1, false);
    assert(host.members.size() == 1 && PlayerCount(host) == 2);
}
}

namespace NetplaySession {
void TestMatch(int count, uint8_t starts) {
    Netplay::Ports ports{starts};
    Session peers[4];
    for (int i = 0; i < count; ++i) {
        if (ports.Owner(i) != i) continue;
        auto& s = peers[i];
        assert(ports.Valid(count, i));
        assert(s.socket.Open(0));
        s.config.ports = ports;
        s.config.sessionId = 99;
        s.config.localSlot = i;
        s.config.playerCount = count;
        for (auto& slot : s.slots) slot.contiguous = s.config.inputDelay - 1;
        for (int p = 0; p < ports.Count(i, count); ++p) {
            for (int f = 3; f <= 24; ++f) {
                auto input = Neutral();
                input.pad.button = (i + p + 1) * 100 + f;
                s.slots[i+p].Put(f, input);
            }
        }
        if (i) s.remotes[0].address = {0x7f000001, peers[0].socket.LocalPort()};
    }
    for (int round = 0; round < 6; ++round) {
        for (int i = count - 1; i >= 0; --i) if (ports.Owner(i) == i) SendAllLocked(peers[i]);
        for (int i = 0; i < count; ++i) {
            if (ports.Owner(i) != i) continue;
            uint8_t bytes[2048];
            Netplay::Address from;
            for (;;) {
                int n = peers[i].socket.ReceiveFrom(from, bytes, sizeof(bytes), 3);
                if (n <= 0) break;
                if (round != 0) HandlePacket(peers[i], from, bytes, n); // lose the first round
            }
        }
    }
    for (int i = 0; i < count; ++i) {
        if (ports.Owner(i) != i) continue;
        for (int p = 0; p < count; ++p) {
            for (int f = 3; f <= 24; ++f) {
                assert(peers[i].slots[p].Has(f));
                assert(peers[i].slots[p].records[f].pad.button == (p + 1) * 100 + f);
            }
        }
    }
}
}

void TestLanHash() {
    std::array<uint8_t, 20> data{0, 0, 0, 1, 0x7f, 0xc0, 0, 0, 0x7f, 0xc0, 0, 0,
                                 0x7f, 0xc0, 0, 0, 0x7f, 0xc0, 0, 0};
    const auto hash = [&] {
        auto* state = XXH3_createState();
        XXH3_64bits_reset(state);
        NetplaySession::HashLanVectors(state, data.data(), data.size());
        const auto value = XXH3_64bits_digest(state);
        XXH3_freeState(state);
        return value;
    };
    const auto initial = XXH3_64bits(data.data(), data.size());
    data[4] = data[12] = 0xff;
    assert(hash() == initial && data[4] == 0xff);
    data[16] = 0xff;
    assert(hash() != initial);
    data[16] = 0x7f;
    data[11] = 1;
    assert(hash() != initial);
    data[11] = 0;
    data[3] = 2;
    assert(hash() != initial);
}

int main() {
    TestLanHash();
    NetplayLobby::TestLobby();
    assert(!Netplay::Ports{5}.Valid(4, 1));
    assert(!Netplay::Ports{1}.Valid(4, 0));
    assert(!Netplay::Ports{9}.Valid(3, 0));
    for (int n = 2; n <= 4; ++n) {
        NetplaySession::TestMatch(n, 0);
        for (int mask = 3; mask < (1 << n); mask += 2) NetplaySession::TestMatch(n, mask);
    }
    std::cout << "LAN lobby, slot ownership and loopback relay tests passed\n";
}
