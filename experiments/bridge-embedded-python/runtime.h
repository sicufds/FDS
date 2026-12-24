#ifndef FDS_EMBEDDED_RUNTIME_H
#define FDS_EMBEDDED_RUNTIME_H
#include <stddef.h>

enum { FDS_HEAP_BYTES = 2 * 1024 * 1024, FDS_OUTPUT_BYTES = 4000, FDS_SOURCE_BYTES = 16384 };
typedef struct {
    int ok;
    int truncated;
    size_t length;
    unsigned char output[FDS_OUTPUT_BYTES];
} fds_result;

/* S2.1: one synthetic test job per process. Caller owns the only result buffer.
 * No host callbacks, descriptors, filesystem paths, or capability tokens. */
int fds_compute_once(const char *source, size_t length, fds_result *result);
#endif
