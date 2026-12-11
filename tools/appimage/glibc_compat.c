// Linux engine for the AppImage: glibc 2.43/2.44 added new versions of these libm functions (CORE-MATH,
// correctly rounded). Linking against them would need glibc 2.43+ (SteamOS has older) and would make float
// results depend on the distro. The engine is linked with -Wl,--wrap=<name> and these wrappers call the
// GLIBC_2.2.5 versions, which every x86-64 glibc has.
#define COMPAT(type, name, params, args)                                         \
    type compat_##name params;                                                   \
    __asm__(".symver compat_" #name "," #name "@GLIBC_2.2.5");                   \
    type __wrap_##name params { return compat_##name args; }

COMPAT(float, acosf, (float x), (x))
COMPAT(float, acoshf, (float x), (x))
COMPAT(float, asinf, (float x), (x))
COMPAT(float, atan2f, (float y, float x), (y, x))
COMPAT(float, atanhf, (float x), (x))
COMPAT(float, coshf, (float x), (x))
COMPAT(double, cosh, (double x), (x))
COMPAT(float, sinhf, (float x), (x))
COMPAT(double, sinh, (double x), (x))
COMPAT(float, sqrtf, (float x), (x))
COMPAT(float, log10f, (float x), (x))
