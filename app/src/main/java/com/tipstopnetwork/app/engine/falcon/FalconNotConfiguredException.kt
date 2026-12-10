package com.tipstopnetwork.app.engine.falcon

/** Thrown when TIP Falcon is started before its settings are complete. */
class FalconNotConfiguredException : IllegalStateException("ابتدا تنظیمات فالکن را کامل کنید")
