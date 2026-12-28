/*
 * Concord Android C ABI header.
 * Derived from:
 *   - third_party/concord/bins/android/src/abi.rs
 *   - third_party/concord/crates/ffi/src/abi.rs
 *   - third_party/concord/crates/ffi/src/callback.rs
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#ifndef CONCORD_ANDROID_H
#define CONCORD_ANDROID_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef void (*ConcordThreadStartFn)(void *context);
typedef void (*ConcordReleaseFn)(void *context);
typedef bool (*ConcordDeliverFn)(void *context, const uint8_t *data, size_t len);

/*
 * VpnService callbacks invoked by Concord from any core worker thread.
 * String parameters (source/target) are NUL-terminated "host:port" strings.
 */
typedef struct ConcordPlatformHost {
    void *context;
    /* Protects socket fd from VPN routing loop (VpnService.protect). */
    bool (*protect)(void *context, int32_t fd);
    /* Returns owning Android UID for (protocol, source, target), or -1 if unknown. */
    int32_t (*resolve_uid)(
        void *context,
        int32_t protocol,
        const char *source,
        const char *target
    );
    /*
     * Writes UTF-8 Android package name for uid into buffer[0..capacity] and returns
     * its byte length (0 if unknown). If return value > capacity, Concord resizes and
     * retries once.
     */
    size_t (*resolve_package)(
        void *context,
        int32_t uid,
        uint8_t *buffer,
        size_t capacity
    );
    /* Called once Concord drops this platform host (nullable). */
    ConcordReleaseFn release;
} ConcordPlatformHost;

/* Starts the process-global Concord runtime once. Returns 0 on success, -1 on failure. */
int32_t concord_start(ConcordThreadStartFn on_thread_start, void *context);

/* Registers or clears (when host == NULL) the active Android VpnService platform host. */
int32_t concord_set_platform_host(const ConcordPlatformHost *host);

/* Opens a JSON-RPC 2.0 callback session. Returns session handle (>0) or 0 if not started. */
uint64_t concord_open_callback(
    ConcordDeliverFn deliver,
    void *context,
    ConcordReleaseFn release
);

/* Sends one complete UTF-8 JSON-RPC 2.0 frame to a session. Returns 1 if queued, 0 otherwise. */
int32_t concord_send(uint64_t session, const uint8_t *data, size_t len);

/* Closes a JSON-RPC 2.0 session and cancels its active subscriptions. */
void concord_close(uint64_t session);

/* Transfers ownership of a TUN file descriptor to Concord; returns handle for tun.start or 0. */
uint64_t concord_adopt_fd(int32_t fd);

/* Optional Dart FFI symbols exported by concord-ffi (unused by native Kotlin/JNI hosts). */
int32_t concord_init_dart_api(const void *data);
uint64_t concord_open(int64_t port);

#ifdef __cplusplus
}
#endif

#endif /* CONCORD_ANDROID_H */
