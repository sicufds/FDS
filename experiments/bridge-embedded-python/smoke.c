#include "runtime.h"
#include <stdio.h>
#include <string.h>

static int validate(const char *source, const char *expected, int success, int truncated) {
    fds_result result;
    int status = fds_compute_once(source, strlen(source), &result);
    size_t length = strlen(expected);
    int valid = status == success && result.ok == success &&
        result.truncated == truncated && result.length == length &&
        memcmp(result.output, expected, length) == 0;
    fds_result second;
    if (fds_compute_once("print(1)", 8, &second) != -1) valid = 0;
    return valid ? 0 : 1;
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    if (!strcmp(argv[1], "arithmetic"))
        return validate("total = 0\nfor i in range(10):\n total += i\nprint(total)", "45\n", 1, 0);
    if (!strcmp(argv[1], "output")) {
        static char expected[FDS_OUTPUT_BYTES + 1];
        memset(expected, 'X', FDS_OUTPUT_BYTES);
        return validate("print('X' * 6000)", expected, 1, 1);
    }
    if (!strcmp(argv[1], "exception"))
        return validate("print('partial')\nraise ValueError('synthetic')", "", 0, 0);
    if (!strcmp(argv[1], "heap"))
        return validate("try:\n value = 'x' * 4194304\nexcept MemoryError:\n print('bounded')", "bounded\n", 1, 0);
    if (!strcmp(argv[1], "no-files"))
        return validate("try:\n open('test.txt')\nexcept NameError:\n print('blocked')", "blocked\n", 1, 0);
    if (!strcmp(argv[1], "no-network"))
        return validate("try:\n import socket\nexcept ImportError:\n print('blocked')", "blocked\n", 1, 0);
    return 2;
}
