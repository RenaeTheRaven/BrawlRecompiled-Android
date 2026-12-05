#include "fifo.hpp"
#include "command_processor.hpp"
#include "../gfx/common.hpp"
#include "../internal.hpp"

#include <atomic>
#include <dlfcn.h>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <exception>
#include <mutex>
#include <thread>
#include <vector>

#if defined(__ANDROID__)
#include <sys/system_properties.h>
#endif

#include "tracy/Tracy.hpp"

namespace aurora::gx::fifo {
static Module Log("aurora::gx::fifo");

namespace detail {
uint8_t* sBufferData = nullptr;
uint32_t sBufferSize = 0;
uint32_t sBufferCapacity = 0;
bool sInDisplayList = false;
uint8_t* sDlBuffer = nullptr;
uint32_t sDlSize = 0;
uint32_t sDlWritePos = 0;
} // namespace detail

void init() {
  constexpr uint32_t initialCapacity = 64 * 1024;
  reset_cp_register_cache();
  free(detail::sBufferData);
  detail::sBufferData = static_cast<uint8_t*>(malloc(initialCapacity));
  detail::sBufferSize = 0;
  detail::sBufferCapacity = initialCapacity;
  detail::sInDisplayList = false;
  detail::sDlBuffer = nullptr;
  detail::sDlSize = 0;
  detail::sDlWritePos = 0;
}

void write_data_grow(const void* data, uint32_t length) {
  uint32_t needed = detail::sBufferSize + length;
  uint32_t newCap = std::max(detail::sBufferCapacity * 2, needed);
  detail::sBufferData = static_cast<uint8_t*>(realloc(detail::sBufferData, newCap));
  std::memcpy(detail::sBufferData + detail::sBufferSize, data, length);
  detail::sBufferSize = needed;
  detail::sBufferCapacity = newCap;
}

void begin_display_list(uint8_t* buf, uint32_t size) {
  detail::sInDisplayList = true;
  detail::sDlBuffer = buf;
  detail::sDlSize = size;
  detail::sDlWritePos = 0;
}

uint32_t end_display_list() {
  detail::sInDisplayList = false;
  uint32_t bytesWritten = detail::sDlWritePos;
  uint32_t padded = (bytesWritten + 31) & ~31u;
  while (detail::sDlWritePos < padded && detail::sDlWritePos < detail::sDlSize) {
    detail::sDlBuffer[detail::sDlWritePos++] = 0;
  }
  detail::sDlBuffer = nullptr;
  detail::sDlSize = 0;
  detail::sDlWritePos = 0;
  return padded;
}

bool in_display_list() { return detail::sInDisplayList; }

// How much of the producer's frame is spent blocked before it may decode the next batch of GX commands.
static void note_drain_wait(uint64_t nanos) noexcept {
  ZoneScopedN("FIFO drain wait");
  TracyPlot("aurora: fifoDrainWaitUs", static_cast<int64_t>(nanos / 1000));
}

// Decode a run of FIFO bytes, submitting the staging batch whenever a draw no longer fits.
static void decode_bytes(const uint8_t* data, uint32_t size, bool bigEndian, const char* what) {
  uint32_t consumed = 0;
  bool retried = false;
  while (consumed < size) {
    const auto count = process(data + consumed, size - consumed, bigEndian);
    if (count == 0 && retried)
      throw gfx::StagingCapacityError(what);
    consumed += count;
    if (consumed >= size) break;
    // process returned with its renderer lock released. No recursive drain.
    gfx::split_staging_batch();
    retried = true;
  }
}

static void decode_display_list(const uint8_t* data, uint32_t size, bool bigEndian) {
  struct ReplayScope {
    bool prev = g_replayingDisplayList;
    ReplayScope() { g_replayingDisplayList = true; }
    ~ReplayScope() { g_replayingDisplayList = prev; }
  } replayScope;
  decode_bytes(data, size, bigEndian, "display list draw does not fit after capacity submission");
}

static void wait_sealed() {
  // SEALED, not DONE.
  const auto waited = aurora::wait_for_frame_worker_sealed();
  if (waited.count() > 0) UNLIKELY {
    note_drain_wait(static_cast<uint64_t>(waited.count()));
  }
}

// ---- GX decode thread ----
// The game thread appends records to a batch; full batches (and every sync point) go to the decode
// thread, which runs them through the command processor in order. Records are 8-byte aligned.
namespace {
enum RecordKind : uint32_t { RecFifo = 1, RecDlBe = 2, RecDlLe = 3, RecCall = 4 };
struct RecordHeader {
  uint32_t kind;
  uint32_t size; // payload bytes
};
struct CallRecord {
  DecodeCall fn;
  uint64_t args[4];
};
constexpr size_t kBatchPublishBytes = 32 * 1024;
constexpr size_t kMaxQueuedBatches = 256;

struct DecodeThread {
  std::mutex mutex;
  std::condition_variable work; // decode thread waits for batches
  std::condition_variable idle; // game thread waits for the queue to empty
  std::deque<std::vector<uint8_t>> queue;
  std::vector<std::vector<uint8_t>> spare;
  std::exception_ptr error;
  std::thread thread;
  std::thread::id id{};
  bool busy = false;
  bool stop = false;
  bool started = false;
};
DecodeThread g_dt;
std::vector<uint8_t> g_batch; // game thread only
std::atomic<uint64_t> g_statBatches{0};
uint64_t g_statSyncs = 0, g_statSyncWaitNs = 0, g_statSyncIdle = 0, g_statFullWaits = 0; // game thread only
// Which callers make the game thread wait (diagnostic): return address -> count, waits only.
constexpr int kSyncSites = 32;
struct SyncSite { void* ra; uint32_t count; uint64_t ns; };
SyncSite g_syncSites[kSyncSites]{};
void* g_syncRa = nullptr;
} // namespace

static bool read_threaded_setting() {
  const char* env = std::getenv("AURORA_GX_THREAD");
  if (env != nullptr) return env[0] == '1';
#if defined(__ANDROID__)
  char value[PROP_VALUE_MAX] = {};
  if (__system_property_get("debug.brawl.gxthread", value) > 0) return value[0] == '1';
  return true;  // on by default on Android; `setprop debug.brawl.gxthread 0` turns it off
#else
  return false;
#endif
}
static std::atomic<int> g_threadedMode{-1};
static uint32_t g_gameAffinitySeen = 0;  // game thread only

bool threaded() noexcept {
  int mode = g_threadedMode.load(std::memory_order_relaxed);
  if (mode < 0) {
    mode = read_threaded_setting() ? 1 : 0;
    g_threadedMode.store(mode, std::memory_order_relaxed);
  }
  return mode == 1;
}

void frame_boundary() noexcept {
  // Called by end_frame after its drain: nothing is queued and the decode thread is idle, so the
  // setting may change here. Re-read about once a second so it can be compared within one match.
  static uint32_t frames = 0;
  ++frames;
  static const bool logStats = [] {
    if (const char* env = std::getenv("AURORA_GX_THREAD_STATS")) return env[0] == '1';
#if defined(__ANDROID__)
    char value[PROP_VALUE_MAX] = {};
    return __system_property_get("debug.brawl.gxstats", value) > 0 && value[0] == '1';
#else
    return false;
#endif
  }();
  if (logStats && threaded() && frames % 120 == 0) {
    Log.info("GX decode: per frame {:.1f} syncs ({:.1f} already idle), wait {:.2f} ms, {:.1f} batches, {} queue-full waits",
             g_statSyncs / 120.0, g_statSyncIdle / 120.0, g_statSyncWaitNs / 120.0 / 1e6,
             g_statBatches.exchange(0) / 120.0, g_statFullWaits);
    g_statSyncs = g_statSyncIdle = g_statSyncWaitNs = g_statFullWaits = 0;
    for (auto& site : g_syncSites) {
      if (site.ra == nullptr) break;
      Dl_info info{};
      dladdr(site.ra, &info);
      Log.info("  sync site {} +0x{:x}: {:.2f}/frame, {:.2f} ms/frame", info.dli_sname ? info.dli_sname : "?",
               reinterpret_cast<uintptr_t>(site.ra) - reinterpret_cast<uintptr_t>(info.dli_fbase),
               site.count / 120.0, site.ns / 120.0 / 1e6);
      site = {};
    }
  }
  aurora::refresh_thread_affinity(aurora::ThreadRole::Game, g_gameAffinitySeen);
  if (frames % 60 != 0) return;
  aurora::reread_thread_affinity_setting();
  const bool want = read_threaded_setting();
  if (want != threaded()) {
    g_threadedMode.store(want ? 1 : 0, std::memory_order_relaxed);
    Log.info("GX decode thread {}", want ? "on" : "off");
  }
}

bool on_decode_thread() noexcept { return g_dt.started && std::this_thread::get_id() == g_dt.id; }

static void run_batch(const std::vector<uint8_t>& batch) {
  size_t pos = 0;
  while (pos + sizeof(RecordHeader) <= batch.size()) {
    RecordHeader header;
    std::memcpy(&header, batch.data() + pos, sizeof header);
    const uint8_t* payload = batch.data() + pos + sizeof header;
    switch (header.kind) {
    case RecFifo:
      wait_sealed();
      decode_bytes(payload, header.size, true, "FIFO draw does not fit after capacity submission");
      break;
    case RecDlBe:
    case RecDlLe:
      wait_sealed();
      decode_display_list(payload, header.size, header.kind == RecDlBe);
      break;
    case RecCall: {
      CallRecord call;
      std::memcpy(&call, payload, sizeof call);
      call.fn(call.args[0], call.args[1], call.args[2], call.args[3]);
      break;
    }
    default:
      break;
    }
    pos += sizeof header + ((header.size + 7u) & ~size_t{7});
  }
}

static void decode_thread_main() {
#if defined(__ANDROID__) || defined(__linux__)
  pthread_setname_np(pthread_self(), "GXDecode");
#endif
  uint32_t affinitySeen = 0;
  std::unique_lock lock(g_dt.mutex);
  for (;;) {
    g_dt.work.wait(lock, [] { return g_dt.stop || !g_dt.queue.empty(); });
    if (g_dt.queue.empty() && g_dt.stop) break;
    auto batch = std::move(g_dt.queue.front());
    g_dt.queue.pop_front();
    g_dt.busy = true;
    lock.unlock();
    aurora::refresh_thread_affinity(aurora::ThreadRole::Decode, affinitySeen);
    if (!g_dt.error) {
      try {
        run_batch(batch);
      } catch (...) {
        // Rethrown on the game thread at its next sync; later batches are dropped until then.
        std::lock_guard errLock(g_dt.mutex);
        if (!g_dt.error) g_dt.error = std::current_exception();
      }
    }
    batch.clear();
    lock.lock();
    if (g_dt.spare.size() < 8) g_dt.spare.push_back(std::move(batch));
    g_dt.busy = false;
    if (g_dt.queue.empty()) g_dt.idle.notify_all();
    else g_dt.idle.notify_all(); // a producer may be waiting for queue space
  }
  g_dt.busy = false;
  g_dt.idle.notify_all();
}

static void ensure_started() {
  if (g_dt.started) return;
  std::lock_guard lock(g_dt.mutex);
  g_dt.stop = false;
  g_dt.thread = std::thread(decode_thread_main);
  g_dt.id = g_dt.thread.get_id();
  g_dt.started = true;
  Log.info("GX decode thread started");
}

static void append_record(uint32_t kind, const void* data, uint32_t size) {
  if (g_batch.capacity() == 0) g_batch.reserve(kBatchPublishBytes * 2);
  const size_t at = g_batch.size();
  const size_t padded = (size + 7u) & ~size_t{7};
  g_batch.resize(at + sizeof(RecordHeader) + padded);
  const RecordHeader header{kind, size};
  std::memcpy(g_batch.data() + at, &header, sizeof header);
  std::memcpy(g_batch.data() + at + sizeof header, data, size);
}

// The game thread waits here (sync points, a full queue), so it keeps the guest's timing alive as
// every other renderer wait does.
static void wait_on_decode(std::unique_lock<std::mutex>& lock, bool (*done)()) {
  while (!g_dt.idle.wait_for(lock, std::chrono::milliseconds(1), done)) {
    lock.unlock();
    aurora::service_frame_worker_wait();
    lock.lock();
  }
}

static void publish_batch() {
  if (g_batch.empty()) return;
  ensure_started();
  std::unique_lock lock(g_dt.mutex);
  if (g_dt.queue.size() >= kMaxQueuedBatches) {
    ++g_statFullWaits;
    wait_on_decode(lock, [] { return g_dt.queue.size() < kMaxQueuedBatches; });
  }
  std::vector<uint8_t> next;
  if (!g_dt.spare.empty()) {
    next = std::move(g_dt.spare.back());
    g_dt.spare.pop_back();
  }
  g_dt.queue.push_back(std::move(g_batch));
  g_batch = std::move(next);
  g_statBatches.fetch_add(1, std::memory_order_relaxed);
  lock.unlock();
  g_dt.work.notify_one();
}

static void move_fifo_to_batch() {
  if (detail::sBufferSize == 0) return;
  append_record(RecFifo, detail::sBufferData, detail::sBufferSize);
  detail::sBufferSize = 0;
}

static void maybe_publish() {
  if (g_batch.size() >= kBatchPublishBytes) publish_batch();
}

static void sync_decode_thread() {
  publish_batch();
  if (!g_dt.started) return;
  std::exception_ptr error;
  {
    std::unique_lock lock(g_dt.mutex);
    ++g_statSyncs;
    if (g_dt.queue.empty() && !g_dt.busy) {
      ++g_statSyncIdle;
    } else {
      const auto t0 = std::chrono::steady_clock::now();
      wait_on_decode(lock, [] { return g_dt.queue.empty() && !g_dt.busy; });
      const uint64_t ns = std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - t0).count();
      g_statSyncWaitNs += ns;
      for (auto& site : g_syncSites) {
        if (site.ra == g_syncRa || site.ra == nullptr) { site.ra = g_syncRa; ++site.count; site.ns += ns; break; }
      }
    }
    std::swap(error, g_dt.error);
  }
  if (error) std::rethrow_exception(error);
}

void flush() {
  if (!threaded()) {
    drain();
    return;
  }
  if (on_decode_thread()) return;
  move_fifo_to_batch();
  maybe_publish();
}

void call_display_list(const uint8_t* data, uint32_t size, bool bigEndian) {
  if (!threaded() || on_decode_thread()) {
    drain(); // on the decode thread the FIFO buffer is the game thread's: nothing of ours is pending
    decode_display_list(data, size, bigEndian);
    return;
  }
  move_fifo_to_batch();
  append_record(bigEndian ? RecDlBe : RecDlLe, data, size);
  maybe_publish();
}

void call(DecodeCall fn, uint64_t a, uint64_t b, uint64_t c, uint64_t d) {
  if (!threaded() || on_decode_thread()) {
    drain();
    fn(a, b, c, d);
    return;
  }
  move_fifo_to_batch();
  const CallRecord record{fn, {a, b, c, d}};
  append_record(RecCall, &record, sizeof record);
  maybe_publish();
}

bool has_pending() noexcept {
  if (detail::sBufferSize != 0) return true;
  if (!threaded() || on_decode_thread()) return false;
  if (!g_batch.empty()) return true;
  std::lock_guard lock(g_dt.mutex);
  return !g_dt.queue.empty() || g_dt.busy;
}

void stop_decode_thread() noexcept {
  if (!g_dt.started) return;
  {
    std::lock_guard lock(g_dt.mutex);
    g_dt.stop = true;
  }
  g_dt.work.notify_all();
  if (g_dt.thread.joinable()) g_dt.thread.join();
  g_dt.started = false;
  g_dt.id = {};
  g_dt.queue.clear();
  g_batch.clear();
}

void drain() {
  if (on_decode_thread()) {
    // Decode-thread code (a queued call) runs in stream order: everything before it is decoded, and
    // the FIFO buffer belongs to the game thread.
    return;
  }
  if (threaded()) {
    g_syncRa = __builtin_return_address(0);
    move_fifo_to_batch();
    sync_decode_thread();
    return;
  }
  wait_sealed();
  if (detail::sBufferSize == 0) {
    return;
  }
  decode_bytes(detail::sBufferData, detail::sBufferSize, true, "FIFO draw does not fit after capacity submission");
  detail::sBufferSize = 0;
}

const uint8_t* get_buffer_data() { return detail::sBufferData; }
uint32_t get_buffer_size() { return detail::sBufferSize; }
void clear_buffer() {
  detail::sBufferSize = 0;
}

} // namespace aurora::gx::fifo
