#pragma once

#include "../internal.hpp"

#include <cstring>

namespace aurora::gx::fifo {

namespace detail {
extern uint8_t* sBufferData;
extern uint32_t sBufferSize;
extern uint32_t sBufferCapacity;
extern bool sInDisplayList;
extern uint8_t* sDlBuffer;
extern uint32_t sDlSize;
extern uint32_t sDlWritePos;
} // namespace detail

void init();

// Out-of-line slow path: grows internal buffer then appends data
void write_data_grow(const void* data, uint32_t length);

inline void write_data(const void* data, const uint32_t length) {
  if (!detail::sInDisplayList)
    LIKELY {
      if (detail::sBufferSize + length <= detail::sBufferCapacity)
        LIKELY {
          std::memcpy(detail::sBufferData + detail::sBufferSize, data, length);
          detail::sBufferSize += length;
          return;
        }
      write_data_grow(data, length);
    }
  else if (detail::sDlWritePos + length <= detail::sDlSize) {
    std::memcpy(detail::sDlBuffer + detail::sDlWritePos, data, length);
    detail::sDlWritePos += length;
  }
}

inline void write_u8(const uint8_t val) {
  if (!detail::sInDisplayList)
    LIKELY {
      if (detail::sBufferSize < detail::sBufferCapacity)
        LIKELY {
          detail::sBufferData[detail::sBufferSize++] = val;
          return;
        }
      write_data_grow(&val, 1);
    }
  else if (detail::sDlWritePos < detail::sDlSize) {
    detail::sDlBuffer[detail::sDlWritePos++] = val;
  }
}

inline void write_u16(const uint16_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_u32(const uint32_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_u64(const uint64_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_f32(const float val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

// Display list recording
void begin_display_list(uint8_t* buf, uint32_t size);
uint32_t end_display_list();
bool in_display_list();

// Drain the internal FIFO buffer through the command processor. When it returns, every GX command
// written before it has been decoded, on the GX decode thread too (a sync point).
void drain();

// GX decode thread (AURORA_GX_THREAD=1, or `setprop debug.brawl.gxthread 1` on Android): the command
// processor runs on its own thread and the game thread only queues bytes. Read once, at first use.
bool threaded() noexcept;
bool on_decode_thread() noexcept;
// Queue the pending FIFO bytes for decoding without waiting (drain() when not threaded).
void flush();
// Queue a display list (copied) for decoding in stream order, without waiting for it.
// Not threaded: decodes it now, as GXCallDisplayList always did.
void call_display_list(const uint8_t* data, uint32_t size, bool bigEndian);
// Run fn(a, b, c, d) on the decode thread, in stream order (now when not threaded).
using DecodeCall = void (*)(uint64_t, uint64_t, uint64_t, uint64_t);
void call(DecodeCall fn, uint64_t a = 0, uint64_t b = 0, uint64_t c = 0, uint64_t d = 0);
// True if anything is waiting to be decoded, here or on the decode thread.
bool has_pending() noexcept;
void stop_decode_thread() noexcept;
// Frame end, after a drain: the one point where the threaded setting may change.
void frame_boundary() noexcept;
// Before the game thread reads or writes decoder state directly: waits for the decode thread.
// Not threaded: nothing (the decoder is always caught up outside drain points).
inline void sync_decoder() {
  if (threaded() && has_pending()) drain();
}

// Internal buffer inspection
const uint8_t* get_buffer_data();
uint32_t get_buffer_size();
void clear_buffer();

} // namespace aurora::gx::fifo
