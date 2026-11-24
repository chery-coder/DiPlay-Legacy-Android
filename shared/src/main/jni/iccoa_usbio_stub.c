/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under AGPL-3.0.
 * Minimal stub implementation of libusbio.so for ICCOA CarLink runtime.
 */
#include <jni.h>

JNIEXPORT void JNICALL Java_com_ucar_connect_aoa_UsbNative_initialize(
    JNIEnv *env, jclass clazz, jint fd) {
    (void)env;
    (void)clazz;
    (void)fd;
}

JNIEXPORT jint JNICALL Java_com_ucar_connect_aoa_UsbNative_bulkRead(
    JNIEnv *env, jclass clazz, jobject conn, jobject ep, jbyteArray buf,
    jint offset, jint len, jlong timeout) {
    (void)env;
    (void)clazz;
    (void)conn;
    (void)ep;
    (void)buf;
    (void)offset;
    (void)len;
    (void)timeout;
    return -1;
}

JNIEXPORT jint JNICALL Java_com_ucar_connect_aoa_UsbNative_bulkWrite(
    JNIEnv *env, jclass clazz, jobject conn, jobject ep, jbyteArray buf,
    jint offset, jint len, jlong timeout) {
    (void)env;
    (void)clazz;
    (void)conn;
    (void)ep;
    (void)buf;
    (void)offset;
    (void)len;
    (void)timeout;
    return -1;
}
