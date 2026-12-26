package ch.tunio.app

import android.app.Application
import ch.tunio.app.data.Library
import ch.tunio.app.engine.AudioStore
import ch.tunio.app.engine.Engine
import ch.tunio.app.engine.HomeServer
import ch.tunio.app.engine.PyWorker
import ch.tunio.app.engine.SpotifyAccount
import ch.tunio.app.player.PlayerController

class TunioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ch.tunio.app.ui.Glass.init(this) // older phones: no glass, for speed
        Library.init(this)
        ch.tunio.app.engine.Jam.init(this)
        ch.tunio.app.engine.VideoMode.init(this)
        Library.fillArtwork() // each song's own cover, looked up one time
        AudioStore.init(this)
        SpotifyAccount.init(this)
        AudioStore.onFailure = { PlayerController.messages.tryEmit(it) }
        PlayerController.init(this)
        PyWorker.init(this)
        ch.tunio.app.engine.WordSync.init(this)
        HomeServer.init(this)
        Engine.start(this)
        ch.tunio.app.engine.VideoMode.resume() // videos that were still being made when Tunio was closed
    }
}
