#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef __ANDROID__
#include <android/log.h>
#define PVJS_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "PureJsNative", __VA_ARGS__)
#else
#include <stdio.h>
#define PVJS_LOGE(...) fprintf(stderr, "[PureJsNative] " __VA_ARGS__)
#endif

#include "quickjs.h"

typedef struct {
    JSRuntime *rt;
    JSContext *ctx;
    JavaVM *jvm;
    jobject hostCallback;
    jmethodID onHostCallMethod;
    int64_t deadlineMs;
    int64_t activeBudgetMs;
} PureJsHandle;

static int64_t now_monotonic_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000LL + (int64_t)(ts.tv_nsec / 1000000LL);
}

static int purejs_interrupt_handler(JSContext *ctx, void *opaque) {
    (void)ctx;
    PureJsHandle *h = (PureJsHandle *)opaque;
    if (h != NULL && h->deadlineMs > 0 && now_monotonic_ms() > h->deadlineMs) {
        return 1;
    }
    return 0;
}

static void throw_java_exception(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "dev/njzy/purevideo/core/plugin/QuickJsException");
    if (cls == NULL) {
        (*env)->ExceptionClear(env);
        cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    }
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg != NULL ? msg : "QuickJS execution error");
        (*env)->DeleteLocalRef(env, cls);
    }
}

static char *format_js_exception(JSContext *ctx, JSValue exc) {
    const char *msg = JS_ToCString(ctx, exc);
    const char *stack = NULL;
    JSValue stackVal = JS_UNDEFINED;
    if (JS_IsObject(exc)) {
        stackVal = JS_GetPropertyStr(ctx, exc, "stack");
        if (!JS_IsUndefined(stackVal) && !JS_IsNull(stackVal) && !JS_IsException(stackVal)) {
            stack = JS_ToCString(ctx, stackVal);
        }
    }
    size_t msgLen = msg ? strlen(msg) : 13;
    size_t stackLen = stack ? strlen(stack) : 0;
    size_t total = msgLen + (stackLen > 0 ? stackLen + 2 : 0) + 1;
    char *out = (char *)malloc(total);
    if (out != NULL) {
        if (stackLen > 0) {
            snprintf(out, total, "%s\n%s", msg ? msg : "Unknown error", stack);
        } else {
            snprintf(out, total, "%s", msg ? msg : "Unknown error");
        }
    }
    if (msg) JS_FreeCString(ctx, msg);
    if (stack) JS_FreeCString(ctx, stack);
    JS_FreeValue(ctx, stackVal);
    return out;
}

static jbyteArray cstr_to_jbytearray(JNIEnv *env, const char *str, size_t len) {
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (arr != NULL && len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)str);
    }
    return arr;
}

static JSValue js_pv_host_call(
    JSContext *ctx,
    JSValueConst this_val,
    int argc,
    JSValueConst *argv
) {
    (void)this_val;
    PureJsHandle *h = (PureJsHandle *)JS_GetContextOpaque(ctx);
    if (h == NULL || h->jvm == NULL || h->hostCallback == NULL || h->onHostCallMethod == NULL) {
        return JS_ThrowInternalError(ctx, "PureVideo host bridge unavailable");
    }
    if (argc < 1) {
        return JS_ThrowTypeError(ctx, "__pv_host_call requires (op, payloadJson)");
    }

    size_t opLen = 0;
    const char *opStr = JS_ToCStringLen(ctx, &opLen, argv[0]);
    if (opStr == NULL) {
        return JS_EXCEPTION;
    }

    size_t payloadLen = 0;
    const char *payloadStr = NULL;
    if (argc >= 2 && !JS_IsUndefined(argv[1]) && !JS_IsNull(argv[1])) {
        payloadStr = JS_ToCStringLen(ctx, &payloadLen, argv[1]);
        if (payloadStr == NULL) {
            JS_FreeCString(ctx, opStr);
            return JS_EXCEPTION;
        }
    } else {
        payloadStr = "{}";
        payloadLen = 2;
    }

    JNIEnv *env = NULL;
    int detachNeeded = 0;
    jint envRes = (*h->jvm)->GetEnv(h->jvm, (void **)&env, JNI_VERSION_1_6);
    if (envRes == JNI_EDETACHED) {
#ifdef __ANDROID__
        if ((*h->jvm)->AttachCurrentThread(h->jvm, &env, NULL) != 0) {
#else
        if ((*h->jvm)->AttachCurrentThread(h->jvm, (void **)&env, NULL) != 0) {
#endif
            JS_FreeCString(ctx, opStr);
            if (argc >= 2 && !JS_IsUndefined(argv[1]) && !JS_IsNull(argv[1])) {
                JS_FreeCString(ctx, payloadStr);
            }
            return JS_ThrowInternalError(ctx, "Failed to attach JNI thread");
        }
        detachNeeded = 1;
    }

    jbyteArray jOp = cstr_to_jbytearray(env, opStr, opLen);
    jbyteArray jPayload = cstr_to_jbytearray(env, payloadStr, payloadLen);

    JS_FreeCString(ctx, opStr);
    if (argc >= 2 && !JS_IsUndefined(argv[1]) && !JS_IsNull(argv[1])) {
        JS_FreeCString(ctx, payloadStr);
    }

    // Pause JS CPU deadline while host performs blocking I/O (HTTP/WebView/Storage)
    int64_t savedBudget = h->activeBudgetMs;
    h->deadlineMs = 0;

    jbyteArray jResult = (jbyteArray)(*env)->CallObjectMethod(
        env,
        h->hostCallback,
        h->onHostCallMethod,
        jOp,
        jPayload
    );

    if (savedBudget > 0) {
        h->deadlineMs = now_monotonic_ms() + savedBudget;
    }

    (*env)->DeleteLocalRef(env, jOp);
    (*env)->DeleteLocalRef(env, jPayload);

    if ((*env)->ExceptionCheck(env)) {
        jthrowable exc = (*env)->ExceptionOccurred(env);
        (*env)->ExceptionClear(env);
        const char *errChars = "Host call failed";
        jstring jErrMsg = NULL;
        if (exc != NULL) {
            jclass throwCls = (*env)->GetObjectClass(env, exc);
            jmethodID getMsg = (*env)->GetMethodID(env, throwCls, "getMessage", "()Ljava/lang/String;");
            if (getMsg != NULL) {
                jErrMsg = (jstring)(*env)->CallObjectMethod(env, exc, getMsg);
                if (jErrMsg != NULL) {
                    errChars = (*env)->GetStringUTFChars(env, jErrMsg, NULL);
                }
            }
            (*env)->DeleteLocalRef(env, throwCls);
            (*env)->DeleteLocalRef(env, exc);
        }
        JSValue jsErr = JS_ThrowPlainError(ctx, "%s", errChars ? errChars : "Host call failed");
        if (jErrMsg != NULL && errChars != NULL) {
            (*env)->ReleaseStringUTFChars(env, jErrMsg, errChars);
        }
        if (jErrMsg != NULL) {
            (*env)->DeleteLocalRef(env, jErrMsg);
        }
        if (jResult != NULL) {
            (*env)->DeleteLocalRef(env, jResult);
        }
        if (detachNeeded) (*h->jvm)->DetachCurrentThread(h->jvm);
        return jsErr;
    }

    JSValue retVal = JS_UNDEFINED;
    if (jResult != NULL) {
        jsize resLen = (*env)->GetArrayLength(env, jResult);
        if (resLen > 0) {
            jbyte *buf = (*env)->GetByteArrayElements(env, jResult, NULL);
            if (buf != NULL) {
                retVal = JS_NewStringLen(ctx, (const char *)buf, (size_t)resLen);
                (*env)->ReleaseByteArrayElements(env, jResult, buf, JNI_ABORT);
            } else {
                retVal = JS_NewStringLen(ctx, "", 0);
            }
        } else {
            retVal = JS_NewStringLen(ctx, "", 0);
        }
        (*env)->DeleteLocalRef(env, jResult);
    }

    if (detachNeeded) {
        (*h->jvm)->DetachCurrentThread(h->jvm);
    }
    return retVal;
}

static int drain_pending_jobs(JSRuntime *rt, PureJsHandle *h, char **errOut) {
    JSContext *ctx1 = NULL;
    for (;;) {
        if (h->deadlineMs > 0 && now_monotonic_ms() > h->deadlineMs) {
            if (errOut != NULL) {
                *errOut = strdup("JavaScript execution timed out");
            }
            return -1;
        }
        int rc = JS_ExecutePendingJob(rt, &ctx1);
        if (rc == 0) {
            return 0;
        }
        if (rc < 0) {
            if (ctx1 != NULL && errOut != NULL) {
                JSValue exc = JS_GetException(ctx1);
                *errOut = format_js_exception(ctx1, exc);
                JS_FreeValue(ctx1, exc);
            }
            return -1;
        }
    }
}

JNIEXPORT jlong JNICALL
Java_dev_njzy_purevideo_core_plugin_QuickJsNativeBridge_nativeCreate(
    JNIEnv *env,
    jobject thiz,
    jobject hostCallback,
    jlong memoryLimitBytes,
    jlong maxStackBytes
) {
    (void)thiz;
    PureJsHandle *h = (PureJsHandle *)calloc(1, sizeof(PureJsHandle));
    if (h == NULL) {
        throw_java_exception(env, "Out of memory creating QuickJS handle");
        return 0;
    }

    if ((*env)->GetJavaVM(env, &h->jvm) != 0) {
        free(h);
        throw_java_exception(env, "Unable to capture JavaVM");
        return 0;
    }

    if (hostCallback != NULL) {
        h->hostCallback = (*env)->NewGlobalRef(env, hostCallback);
        jclass cbCls = (*env)->GetObjectClass(env, hostCallback);
        h->onHostCallMethod = (*env)->GetMethodID(env, cbCls, "onHostCallBytes", "([B[B)[B");
        (*env)->DeleteLocalRef(env, cbCls);
        if (h->onHostCallMethod == NULL) {
            (*env)->DeleteGlobalRef(env, h->hostCallback);
            free(h);
            throw_java_exception(env, "Missing onHostCallBytes([B[B)[B on HostBridgeCallback");
            return 0;
        }
    }

    h->rt = JS_NewRuntime();
    if (h->rt == NULL) {
        if (h->hostCallback) (*env)->DeleteGlobalRef(env, h->hostCallback);
        free(h);
        throw_java_exception(env, "JS_NewRuntime failed");
        return 0;
    }

    if (memoryLimitBytes > 0) {
        JS_SetMemoryLimit(h->rt, (size_t)memoryLimitBytes);
    }
    if (maxStackBytes > 0) {
        JS_SetMaxStackSize(h->rt, (size_t)maxStackBytes);
    }
    JS_SetInterruptHandler(h->rt, purejs_interrupt_handler, h);

    h->ctx = JS_NewContext(h->rt);
    if (h->ctx == NULL) {
        JS_FreeRuntime(h->rt);
        if (h->hostCallback) (*env)->DeleteGlobalRef(env, h->hostCallback);
        free(h);
        throw_java_exception(env, "JS_NewContext failed");
        return 0;
    }

    JS_SetContextOpaque(h->ctx, h);

    JSValue global = JS_GetGlobalObject(h->ctx);
    JS_SetPropertyStr(
        h->ctx,
        global,
        "__pv_host_call",
        JS_NewCFunction(h->ctx, js_pv_host_call, "__pv_host_call", 2)
    );
    JS_FreeValue(h->ctx, global);

    return (jlong)(uintptr_t)h;
}

JNIEXPORT jbyteArray JNICALL
Java_dev_njzy_purevideo_core_plugin_QuickJsNativeBridge_nativeEval(
    JNIEnv *env,
    jobject thiz,
    jlong handlePtr,
    jbyteArray codeBytes,
    jstring filename,
    jlong timeoutMs
) {
    (void)thiz;
    PureJsHandle *h = (PureJsHandle *)(uintptr_t)handlePtr;
    if (h == NULL || h->ctx == NULL || h->rt == NULL) {
        throw_java_exception(env, "QuickJS engine is closed");
        return NULL;
    }
    if (codeBytes == NULL) {
        return cstr_to_jbytearray(env, "", 0);
    }

    jsize codeLen = (*env)->GetArrayLength(env, codeBytes);
    char *codeBuf = (char *)malloc((size_t)codeLen + 1);
    if (codeBuf == NULL) {
        throw_java_exception(env, "Out of memory allocating script buffer");
        return NULL;
    }
    if (codeLen > 0) {
        (*env)->GetByteArrayRegion(env, codeBytes, 0, codeLen, (jbyte *)codeBuf);
    }
    codeBuf[codeLen] = '\0';

    const char *fname = filename ? (*env)->GetStringUTFChars(env, filename, NULL) : "<eval>";

    h->activeBudgetMs = timeoutMs > 0 ? (int64_t)timeoutMs : 15000LL;
    h->deadlineMs = now_monotonic_ms() + h->activeBudgetMs;

    JSValue val = JS_Eval(h->ctx, codeBuf, (size_t)codeLen, fname ? fname : "<eval>", JS_EVAL_TYPE_GLOBAL);

    free(codeBuf);
    if (filename && fname) {
        (*env)->ReleaseStringUTFChars(env, filename, fname);
    }

    if (JS_IsException(val)) {
        JSValue exc = JS_GetException(h->ctx);
        char *errMsg = format_js_exception(h->ctx, exc);
        JS_FreeValue(h->ctx, exc);
        h->deadlineMs = 0;
        throw_java_exception(env, errMsg ? errMsg : "JavaScript exception");
        free(errMsg);
        return NULL;
    }

    char *jobErr = NULL;
    if (drain_pending_jobs(h->rt, h, &jobErr) < 0) {
        JS_FreeValue(h->ctx, val);
        h->deadlineMs = 0;
        throw_java_exception(env, jobErr ? jobErr : "JavaScript job error");
        free(jobErr);
        return NULL;
    }

    if (JS_IsPromise(val)) {
        JSPromiseStateEnum state = JS_PromiseState(h->ctx, val);
        while (state == JS_PROMISE_PENDING) {
            if (drain_pending_jobs(h->rt, h, &jobErr) < 0) {
                JS_FreeValue(h->ctx, val);
                h->deadlineMs = 0;
                throw_java_exception(env, jobErr ? jobErr : "Promise execution error");
                free(jobErr);
                return NULL;
            }
            state = JS_PromiseState(h->ctx, val);
            if (state == JS_PROMISE_PENDING) {
                JS_FreeValue(h->ctx, val);
                h->deadlineMs = 0;
                throw_java_exception(env, "Unresolved Promise returned from plugin call");
                return NULL;
            }
        }
        JSValue settled = JS_PromiseResult(h->ctx, val);
        JS_FreeValue(h->ctx, val);
        if (state == JS_PROMISE_REJECTED) {
            char *errMsg = format_js_exception(h->ctx, settled);
            JS_FreeValue(h->ctx, settled);
            h->deadlineMs = 0;
            throw_java_exception(env, errMsg ? errMsg : "Promise rejected");
            free(errMsg);
            return NULL;
        }
        val = settled;
    }

    h->deadlineMs = 0;

    jbyteArray outArr = NULL;
    if (JS_IsUndefined(val) || JS_IsNull(val)) {
        outArr = cstr_to_jbytearray(env, "", 0);
    } else if (JS_IsString(val)) {
        size_t outLen = 0;
        const char *str = JS_ToCStringLen(h->ctx, &outLen, val);
        if (str != NULL) {
            outArr = cstr_to_jbytearray(env, str, outLen);
            JS_FreeCString(h->ctx, str);
        } else {
            outArr = cstr_to_jbytearray(env, "", 0);
        }
    } else {
        JSValue jsonVal = JS_JSONStringify(h->ctx, val, JS_UNDEFINED, JS_UNDEFINED);
        if (!JS_IsException(jsonVal) && JS_IsString(jsonVal)) {
            size_t outLen = 0;
            const char *str = JS_ToCStringLen(h->ctx, &outLen, jsonVal);
            if (str != NULL) {
                outArr = cstr_to_jbytearray(env, str, outLen);
                JS_FreeCString(h->ctx, str);
            } else {
                outArr = cstr_to_jbytearray(env, "", 0);
            }
        } else {
            if (JS_IsException(jsonVal)) {
                JSValue ignored = JS_GetException(h->ctx);
                JS_FreeValue(h->ctx, ignored);
            }
            size_t outLen = 0;
            const char *str = JS_ToCStringLen(h->ctx, &outLen, val);
            if (str != NULL) {
                outArr = cstr_to_jbytearray(env, str, outLen);
                JS_FreeCString(h->ctx, str);
            } else {
                outArr = cstr_to_jbytearray(env, "", 0);
            }
        }
        JS_FreeValue(h->ctx, jsonVal);
    }

    JS_FreeValue(h->ctx, val);
    return outArr;
}

JNIEXPORT void JNICALL
Java_dev_njzy_purevideo_core_plugin_QuickJsNativeBridge_nativeDestroy(
    JNIEnv *env,
    jobject thiz,
    jlong handlePtr
) {
    (void)thiz;
    PureJsHandle *h = (PureJsHandle *)(uintptr_t)handlePtr;
    if (h == NULL) return;
    if (h->ctx != NULL) {
        JS_FreeContext(h->ctx);
        h->ctx = NULL;
    }
    if (h->rt != NULL) {
        JS_FreeRuntime(h->rt);
        h->rt = NULL;
    }
    if (h->hostCallback != NULL) {
        (*env)->DeleteGlobalRef(env, h->hostCallback);
        h->hostCallback = NULL;
    }
    free(h);
}
