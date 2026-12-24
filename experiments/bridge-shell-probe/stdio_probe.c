/* B2.1 authorized ADB transport experiment, disposable emulator only.
 * No socket listener, arbitrary commands, argument parsing, or device access. */
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static int exchange(const char expected[8], const char reply[8]) {
    char input[8];
    if (fread(input, 1, sizeof(input), stdin) != sizeof(input) ||
        memcmp(input, expected, sizeof(input)) != 0) return 0;
    return fwrite(reply, 1, 8, stdout) == 8 && fflush(stdout) == 0;
}

int main(int argc, char **argv) {
    (void)argv;
    if (argc != 1 || getuid() != 2000 || geteuid() != 2000) return 1;
    alarm(30);
    if (!exchange("FDSHELLO", "FDSREADY")) return 2;
    if (!exchange("FDSSTOP!", "FDSBYE!!")) return 3;
    return 0;
}
