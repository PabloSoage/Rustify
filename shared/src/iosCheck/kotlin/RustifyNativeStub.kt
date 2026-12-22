// shared/src/iosCheck/kotlin/RustifyNativeStub.kt
@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("UNUSED_PARAMETER", "FunctionName")

package com.varuna.rustify.native

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi

// The signatures the `rustify` cinterop generates from core_engine/include/rustify.h, for
// `-Prustify.ioscheck=true` only: a cinterop needs a Mac, compiling Kotlin for iOS does not. Never
// linked into anything; a real iOS build does not see this folder (shared/build.gradle.kts).

fun rustify_call(method: String?, args_json: String?): CPointer<ByteVar>? = null

fun rustify_free(s: CPointer<ByteVar>?) = Unit

fun rustify_version(): CPointer<ByteVar>? = null
