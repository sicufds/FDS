#include <jni.h>
#include "runtime.h"

/* Fixed JNI transport only: source bytes -> [ok, truncated, ...UTF-8 output].
 * No Java object, filesystem handle, network or tool callback enters the VM. */
JNIEXPORT jbyteArray JNICALL
Java_app_fds_core_isolation_EmbeddedPythonRuntime_executeNative(JNIEnv *env, jobject self,
                                                               jbyteArray source) {
    (void)self;
    if (!source) return NULL;
    jsize size = (*env)->GetArrayLength(env, source);
    if (size <= 0 || size > FDS_SOURCE_BYTES) return NULL;
    char bytes[FDS_SOURCE_BYTES];
    (*env)->GetByteArrayRegion(env, source, 0, size, (jbyte *)bytes);
    if ((*env)->ExceptionCheck(env)) return NULL;
    fds_result result;
    int status = fds_compute_once(bytes, (size_t)size, &result);
    if (status < 0 || status > 1 || result.ok != status || result.length > FDS_OUTPUT_BYTES ||
        (result.truncated != 0 && result.truncated != 1) ||
        (!result.ok && (result.length != 0 || result.truncated))) return NULL;
    jbyteArray reply = (*env)->NewByteArray(env, (jsize)(result.length + 2));
    if (!reply) return NULL;
    jbyte header[2] = {(jbyte)result.ok, (jbyte)result.truncated};
    (*env)->SetByteArrayRegion(env, reply, 0, 2, header);
    if ((*env)->ExceptionCheck(env)) return NULL;
    if (result.length)
        (*env)->SetByteArrayRegion(env, reply, 2, (jsize)result.length, (const jbyte *)result.output);
    return (*env)->ExceptionCheck(env) ? NULL : reply;
}
