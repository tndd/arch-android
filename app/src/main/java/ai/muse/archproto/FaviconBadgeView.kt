package ai.muse.archproto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * Reusable favicon badge shared across sidebar rows, RecyclerView tabs,
 * command bar, settings hero card, and the history/archive library.
 * Uses bilinear-filtered [BitmapDrawable] rendering so scaled favicons stay
 * crisp without jagged edges, and tracks [boundHost] to stay safe across
 * RecyclerView recycling.
 */
internal class FaviconBadgeView(
    context: Context,
    sizeDp: Int = 22,
    outerCornerDp: Int = 6,
    innerCornerDp: Int = 4,
    insetDp: Int = 1
) : FrameLayout(context) {

    private val fallbackText: TextView
    private val imageView: ImageView
    private var boundHost: String = ""
    private var boundBitmapRef: Bitmap? = null

    private fun dpI(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Int): Float = v * resources.displayMetrics.density

    private fun roundedBg(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpF(radiusDp)
    }

    init {
        background = roundedBg(Color.argb(0x14, 0xFF, 0xFF, 0xFF), outerCornerDp)
        fallbackText = TextView(context).apply {
            textSize = if (sizeDp >= 28) 13.5f else 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        imageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dpF(innerCornerDp))
                }
            }
            clipToOutline = true
            visibility = View.GONE
        }
        addView(fallbackText, LayoutParams(-1, -1))
        val inset = dpI(insetDp)
        addView(imageView, LayoutParams(-1, -1).apply {
            setMargins(inset, inset, inset, inset)
        })
    }

    private fun applyBitmap(bmp: Bitmap) {
        if (boundBitmapRef === bmp && imageView.visibility == View.VISIBLE) return
        boundBitmapRef = bmp
        val drawable = BitmapDrawable(resources, bmp).apply {
            isFilterBitmap = true
            setAntiAlias(true)
        }
        imageView.setImageDrawable(drawable)
        imageView.visibility = View.VISIBLE
        fallbackText.visibility = View.GONE
    }

    fun bind(url: String, cache: FaviconCache?) {
        val rawHost = Uri.parse(url).host ?: ""
        val normHost = rawHost.removePrefix("www.")
        boundHost = rawHost
        val hue = ((normHost.ifEmpty { "?" }).hashCode() and 0xFFFFFF) % 360
        val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
        fallbackText.text = normHost.firstOrNull()?.uppercase() ?: "?"
        fallbackText.background = roundedBg(bg, 11)

        val cached = cache?.getCached(rawHost)
        if (cached != null) {
            applyBitmap(cached)
        } else {
            boundBitmapRef = null
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
            fallbackText.visibility = View.VISIBLE
            if (cache != null && rawHost.isNotBlank()) {
                cache.fetch(rawHost) { bmp ->
                    if (boundHost == rawHost) {
                        applyBitmap(bmp)
                    }
                }
            }
        }
    }
}
