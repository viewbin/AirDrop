package air.drop.app

import android.app.Application

class AirDropApp : Application() {
    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        engine = Engine(this, settings)
    }

    companion object {
        lateinit var settings: Settings
        lateinit var engine: Engine
    }
}
