package io.github.nexalloy.cachekey.second

import io.github.nexalloy.FindMethodFunc
import io.github.nexalloy.morphe.findMethodDirect
import io.github.nexalloy.morphe.Fingerprint

object OnCreateFingerprint : Fingerprint(name = "onCreate")

val onCreateFingerprint: FindMethodFunc = findMethodDirect { error("never resolved") }
