package com.forevercast.app.youtube

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider

/**
 * Official Google Cast OptionsProvider registered in AndroidManifest.xml.
 *
 * Uses Google's official Default Media Receiver App ID (`CC1AD845`) for compatible
 * Google Cast devices on the same Wi-Fi network. Does not use unofficial or private
 * YouTube receiver IDs and does not bypass DRM.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
