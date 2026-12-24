#include <stdint.h>
#include <string.h>
#include "py/compile.h"
#include "py/runtime.h"
#include "py/stackctrl.h"
#include "port/micropython_embed.h"
#include "runtime.h"

/* Fixed, aligned MicroPython GC arena; not a whole-process RSS limit. */
static _Alignas(max_align_t) unsigned char heap[FDS_HEAP_BYTES];
static fds_result *active;
static int used;

/* Replaces the example port's stdout implementation. No dynamic buffer or printf. */
void mp_hal_stdout_tx_strn_cooked(const char *text, size_t length) {
    if (active == NULL) return;
    size_t room = sizeof(active->output) - active->length;
    size_t count = length < room ? length : room;
    if (count != length) active->truncated = 1;
    memcpy(active->output + active->length, text, count);
    active->length += count;
}

/* Keep VM execution below the caller's stack anchor for GC scanning. */
static __attribute__((noinline)) int execute_text(const char *source, size_t length) {
    nlr_buf_t frame;
    if (nlr_push(&frame)) {
        /* Do not format arbitrary exception objects or return partial output. */
        return 0;
    }
    mp_lexer_t *lexer = mp_lexer_new_from_str_len(MP_QSTR__lt_stdin_gt_, source, length, false);
    qstr name = lexer->source_name;
    mp_parse_tree_t tree = mp_parse(lexer, MP_PARSE_FILE_INPUT);
    mp_obj_t code = mp_compile(&tree, name, true);
    mp_call_function_0(code);
    nlr_pop();
    return 1;
}

int fds_compute_once(const char *source, size_t length, fds_result *result) {
    if (!result) return -1;
    memset(result, 0, sizeof(*result));
    if (used || !source || !length || length > FDS_SOURCE_BYTES ||
        memchr(source, 0, length) != NULL) return -1;
    used = 1;
    uintptr_t stack_anchor = 0;
    active = result;
    mp_embed_init(heap, sizeof(heap), &stack_anchor);
    mp_stack_set_limit(128 * 1024);
    int ok = execute_text(source, length);
    mp_embed_deinit();
    active = NULL;
    if (!ok) {
        memset(result, 0, sizeof(*result));
        return 0;
    }
    result->ok = 1;
    return 1;
}
