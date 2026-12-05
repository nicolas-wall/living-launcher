package ar.living.launcher

import android.service.dreams.DreamService
import android.widget.ImageView

/** System screensaver that shows the same photos as the launcher background. */
class PhotoDream : DreamService() {
    private var slideshow: Slideshow? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        setContentView(R.layout.dream)
        slideshow = Slideshow(findViewById<ImageView>(R.id.bgA), findViewById(R.id.bgB), this, Config(this))
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        slideshow?.start()
    }

    override fun onDreamingStopped() {
        slideshow?.stop()
        super.onDreamingStopped()
    }
}
