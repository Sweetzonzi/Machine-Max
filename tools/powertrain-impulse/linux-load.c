// Standalone ABI smoke test. This one JNI query in Libbulletjme 23.2.0 is a constant
// selected by BT_USE_DOUBLE_PRECISION. It does not access JNIEnv or jclass.
#include <dlfcn.h>
#include <gnu/libc-version.h>
#include <jni.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char **argv) {
    if (argc != 2 || strcmp(gnu_get_libc_version(), "2.28") != 0) {
        fprintf(stderr, "Expected the isolated glibc 2.28 loader and one library path\n");
        return 2;
    }
    void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        fprintf(stderr, "%s\n", dlerror());
        return 1;
    }
    typedef jboolean (JNICALL *PrecisionQuery)(JNIEnv *, jclass);
    PrecisionQuery query = (PrecisionQuery) dlsym(lib, "Java_com_jme3_bullet_util_NativeLibrary_isDoublePrecision");
    if (!query || !dlsym(lib, "Java_io_github_sweetzonzi_machine_1max_probe_ObservedAxle_arm")
               || !dlsym(lib, "Java_io_github_sweetzonzi_machine_1max_probe_ObservedAxle_finish")) {
        fprintf(stderr, "Missing JNI export in the axle experiment\n");
        return 1;
    }
    int dp = query(NULL, NULL) == JNI_TRUE;
    printf("glibc=%s dlopen=OK axle=OK double=%s\n", gnu_get_libc_version(), dp ? "true" : "false");
    return dp ? 0 : 1;
}
