// SPDX-License-Identifier: GPL-3.0-only
// Rootless-only helper entry point for the Android ARM64 companion.
// Keep this entry point on stdin/stdout; no debug socket or privileged fallback.
#include "helper/rootless_server.h"
#include <cstdio>
#include <csignal>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

int main(int argc, char **argv) {
    signal(SIGPIPE, SIG_IGN);
    std::string base, lib = argc ? argv[0] : "";
    bool rootless = false;
    lib = lib.substr(0, lib.find_last_of('/'));
    for (int i = 1; i < argc; ++i) {
        std::string arg(argv[i]);
        if (arg == "--rootless") rootless = true;
        else if (arg == "--base" && i + 1 < argc) base = argv[++i];
        else if (arg == "--libdir" && i + 1 < argc) lib = argv[++i];
        else { std::fprintf(stderr, "unexpected argument %s\n", arg.c_str()); return 2; }
    }
    if (!rootless || base.size() < 2 || base.front() != '/' || lib.empty() || lib.front() != '/' || geteuid() == 0) {
        std::fprintf(stderr, "expected app uid and --rootless --base <private instances directory> [--libdir <native library directory>]\n");
        return 2;
    }
    umask(022);
    vine::RootlessServer server(STDIN_FILENO, STDOUT_FILENO, {base, lib});
    return server.run();
}

