package com.varuna.rustify.ui

import coil3.request.ImageRequest
import coil3.request.allowHardware

actual fun ImageRequest.Builder.readable(): ImageRequest.Builder = allowHardware(false)
