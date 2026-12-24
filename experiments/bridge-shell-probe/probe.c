/* B2.0 disposable emulator experiment. No command execution or device queries.
 * Kernel peer credentials, one admitted client, fixed messages, finite lifetime.
 * Requires explicitly authorized ADB launch; never launched by model tools. */
#define _GNU_SOURCE
#include <errno.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

static int read_exact(int fd, char *out, size_t size) {
    while (size) {
        ssize_t n = recv(fd, out, size, 0);
        if (n <= 0) return 0;
        out += n;
        size -= (size_t)n;
    }
    return 1;
}

static int fixed_exchange(int fd, const char request[8], const char reply[8]) {
    char input[8];
    if (!read_exact(fd, input, sizeof(input)) || memcmp(input, request, 8)) return 0;
    return send(fd, reply, 8, MSG_NOSIGNAL) == 8;
}

int main(int argc, char **argv) {
    /* Fail closed if launched as root or as an ordinary app. */
    if (getuid() != 2000 || geteuid() != 2000 || argc != 3) return 1;
    const char *name = argv[1];
    if (strlen(name) != 39 || strncmp(name, "fds-b2-", 7) ||
        strspn(name + 7, "0123456789abcdef") != 32) return 2;
    char *end = NULL;
    errno = 0;
    long host = strtol(argv[2], &end, 10);
    if (errno || !end || *end || host < 10000 || host > 19999) return 3;
    /* Bound lifetime even if an unexpected client connects or hangs. */
    alarm(90);
    int listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (listener < 0) return 4;
    struct sockaddr_un address = {0};
    address.sun_family = AF_UNIX;
    memcpy(address.sun_path + 1, name, strlen(name));
    socklen_t len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + strlen(name));
    if (bind(listener, (struct sockaddr *)&address, len) || listen(listener, 4)) {
        close(listener);
        return 5;
    }
    puts("FDS_B2_LISTENING");
    fflush(stdout);
    int result = 6;
    for (int attempt = 0; attempt < 8; ++attempt) {
        int fd = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
        if (fd < 0) break;
        struct ucred peer = {0};
        socklen_t n = sizeof(peer);
        if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &n) ||
            n != sizeof(peer) || peer.uid != (uid_t)host) {
            close(fd);
            continue;
        }
        struct timeval timeout = {.tv_sec = 3, .tv_usec = 0};
        if (setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) ||
            setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout))) {
            close(fd);
            break;
        }
        /* Exactly one trusted Android app connection, then terminate. */
        if (fixed_exchange(fd, "FDSHELLO", "FDSREADY") &&
            fixed_exchange(fd, "FDSSTOP!", "FDSBYE!!")) result = 0;
        close(fd);
        break;
    }
    close(listener);
    if (!result) puts("FDS_B2_STOPPED");
    return result;
}
