package pl.szybkatv

import android.app.Application

/** Only the texts of the app, without the rest of [App]. */
class Words : Application() {
    override fun onCreate() { super.onCreate(); Texts.start(this, "pl") }
}
