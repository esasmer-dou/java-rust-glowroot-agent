#include <jni.h>
#include <stdio.h>

/* Symbol-absence compatibility only. This is not a telemetry engine/payload fixture. */
static jlong http_calls;
static jlong error_calls;

#define METHOD(name) Java_com_reactor_glowroot_agent_runtime_NativeTelemetry_##name

JNIEXPORT jint JNICALL METHOD(nativeGlowrootAbiVersion)(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return 6;
}

JNIEXPORT jint JNICALL METHOD(nativeOperationApiVersion)(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return 1;
}

JNIEXPORT void JNICALL METHOD(nativeConfigure)(
        JNIEnv *env, jclass type, jstring collector, jstring agent, jstring application,
        jstring hostname, jstring java_version, jstring java_vm, jstring agent_version,
        jlong pid, jlong started, jint interval, jint connect_timeout, jint request_timeout,
        jint slow, jint sample_rate, jint traces, jint routes, jint export_bytes,
        jint profile, jint sql, jint errors, jint frames, jint error_bytes) {
    (void)env; (void)type; (void)collector; (void)agent; (void)application;
    (void)hostname; (void)java_version; (void)java_vm; (void)agent_version;
    (void)pid; (void)started; (void)interval; (void)connect_timeout; (void)request_timeout;
    (void)slow; (void)sample_rate; (void)traces; (void)routes; (void)export_bytes;
    (void)profile; (void)sql; (void)errors; (void)frames; (void)error_bytes;
}

JNIEXPORT void JNICALL METHOD(nativeStart)(JNIEnv *env, jclass type) {
    (void)env; (void)type;
}

JNIEXPORT void JNICALL METHOD(nativeStop)(JNIEnv *env, jclass type) {
    (void)env; (void)type;
}

JNIEXPORT jlong JNICALL METHOD(nativeUpdateProfile)(JNIEnv *env, jclass type, jint profile) {
    (void)env; (void)type; (void)profile;
    return 1;
}

JNIEXPORT jboolean JNICALL METHOD(nativeAwaitProfileRelease)(
        JNIEnv *env, jclass type, jlong transition, jint timeout) {
    (void)env; (void)type; (void)transition; (void)timeout;
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL METHOD(nativeRegisterHttpRoute)(
        JNIEnv *env, jclass type, jstring method, jstring route) {
    (void)env; (void)type; (void)method; (void)route;
    return 0;
}

JNIEXPORT void JNICALL METHOD(nativeRecordHttp)(
        JNIEnv *env, jclass type, jint slot, jint status, jlong duration, jint weight) {
    (void)env; (void)type; (void)status; (void)duration; (void)weight;
    if (slot >= 0) http_calls++;
}

JNIEXPORT jboolean JNICALL METHOD(nativeRecordError)(
        JNIEnv *env, jclass type, jint slot, jlong duration, jthrowable error) {
    (void)env; (void)type; (void)duration; (void)error;
    if (slot >= 0) error_calls++;
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL METHOD(nativeDiagnosticsJson)(JNIEnv *env, jclass type) {
    (void)type;
    char state[160];
    (void)snprintf(state, sizeof(state), "{\"http_calls\":%lld,\"error_calls\":%lld}",
            (long long)http_calls, (long long)error_calls);
    return (*env)->NewStringUTF(env, state);
}

/* nativeRecordHttpCompletion is deliberately absent. */
