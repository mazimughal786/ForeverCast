package com.forevercast.app

import android.app.Application
import com.forevercast.app.dlna.DlnaReceiverRepository
import com.forevercast.app.network.NetworkUtils
import com.forevercast.app.streaming.LocalMediaServer

class ForeverCastApp : Application() {

    lateinit var receiverRepository: DlnaReceiverRepository
        private set

    lateinit var mediaServer: LocalMediaServer
        private set

    override fun onCreate() {
        super.onCreate()
        receiverRepository = DlnaReceiverRepository(this)
        mediaServer = LocalMediaServer(
            preferredPort = 8888,
            hostIpProvider = { NetworkUtils.getLocalIpv4Address(this) }
        )
    }

    override fun onTerminate() {
        mediaServer.close()
        receiverRepository.release()
        super.onTerminate()
    }
}
