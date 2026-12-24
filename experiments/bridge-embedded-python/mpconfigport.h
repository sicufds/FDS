#pragma once
#include <port/mpconfigport_common.h>

/* Minimal, no external filesystem/import, sockets, FFI, or binary module loader.
 * This is intentionally a small Python subset, not an AndroidPlatform port. */
#define MICROPY_CONFIG_ROM_LEVEL (MICROPY_CONFIG_ROM_LEVEL_MINIMUM)
#define MICROPY_ENABLE_COMPILER (1)
#define MICROPY_ENABLE_GC (1)
#define MICROPY_STACK_CHECK (1)
#define MICROPY_ENABLE_EXTERNAL_IMPORT (0)
#define MICROPY_PERSISTENT_CODE_LOAD (0)
#define MICROPY_PY_BUILTINS_OPEN (0)
#define MICROPY_PY_GC (0)
