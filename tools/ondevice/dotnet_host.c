// Starts a self-contained .NET app (the translator) from a folder that cannot hold executables.
//
// Android lets an app execute files only from its native library folder (and those must be named lib*.so), so the
// translator's own apphost cannot run from where its files are unpacked. This stand-in apphost lives in the native
// library folder as libdotnethost.so and runs the app the way apphost does, through hostfxr:
//
//   libdotnethost.so <app dir> <app>.dll [arguments...]
//
// Build: aarch64-linux-android30-clang -O2 -o libdotnethost.so dotnet_host.c -ldl
#include <dlfcn.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef int (*hostfxr_main_startupinfo_fn)(int argc, const char **argv, const char *host_path,
                                           const char *dotnet_root, const char *app_path);

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <app dir> <app.dll> [arguments...]\n", argv[0]);
        return 2;
    }
    char dir[PATH_MAX], app[PATH_MAX], fxr[PATH_MAX], host[PATH_MAX];
    if (!realpath(argv[1], dir)) {
        perror(argv[1]);
        return 2;
    }
    snprintf(app, sizeof app, "%s/%s", dir, argv[2]);
    snprintf(fxr, sizeof fxr, "%s/libhostfxr.so", dir);
    // hostfxr takes the apphost's own path to find the app beside it.
    snprintf(host, sizeof host, "%s/%.*s", dir, (int) (strlen(argv[2]) - 4), argv[2]);

    void *lib = dlopen(fxr, RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        fprintf(stderr, "cannot load %s: %s\n", fxr, dlerror());
        return 2;
    }
    hostfxr_main_startupinfo_fn run = (hostfxr_main_startupinfo_fn) dlsym(lib, "hostfxr_main_startupinfo");
    if (!run) {
        fprintf(stderr, "hostfxr_main_startupinfo missing: %s\n", dlerror());
        return 2;
    }
    // argv for the app: its own path first, then the arguments.
    const char **args = calloc((size_t) argc, sizeof *args);
    args[0] = host;
    for (int i = 3; i < argc; ++i) args[i - 2] = argv[i];
    return run(argc - 2, args, host, dir, app);
}
