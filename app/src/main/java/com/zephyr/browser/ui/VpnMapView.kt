package com.zephyr.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import com.zephyr.browser.proxy.VpnGeo
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * v1.9.22: the VPN screen's mini world map.
 *
 * A dotted world (land polygons below, sampled once into a dot grid), "you" and
 * the servers of the profiles as markers. Connecting zooms the camera so that
 * you and the server fill the view and draws a dashed arc; once the tunnel is up
 * a point flies along the arc and settles on the server's city. Disconnecting
 * zooms back out.
 *
 * Map units: x = longitude + 180 (0..360), y = 90 − latitude. Everything is drawn
 * on a Canvas: no tiles, no network, a few KB of outline data. Animations run
 * only while the view is attached.
 */
class VpnMapView(context: Context) : View(context) {

    companion object {
        const val IDLE = 0
        const val CONNECTING = 1
        const val CONNECTED = 2

        private const val STEP = 3.2f
        private const val MIN_SPAN = 60f     // map units the camera always keeps in view
        private const val MAX_ZOOM = 3f
        private const val NEAR = 2.5f        // closer than this: you and the exit are one place
        private const val TOP = -12f        // map units shown: y from TOP …
        private const val SPAN_Y = 179f     // … SPAN_Y tall, x 0..360

        // simplified coastlines, map units (x,y pairs)
        private val LAND: Array<FloatArray> = arrayOf(
            floatArrayOf(12f,25f,20f,20f,40f,20f,60f,18f,85f,18f,100f,20f,115f,28f,125f,38f,114f,45f,110f,49f,104f,55f,99f,60f,100f,65f,98f,62f,92f,60f,83f,63f,83f,68f,88f,72f,93f,69f,97f,75f,102f,81f,100f,82f,94f,78f,88f,75f,75f,70f,70f,66f,65f,60f,62f,56f,56f,50f,56f,42f,50f,36f,40f,30f,28f,32f,15f,30f),
            floatArrayOf(125f,30f,135f,30f,160f,20f,160f,10f,140f,7f,115f,10f,108f,13f,122f,20f),
            floatArrayOf(100f,82f,108f,78f,120f,80f,130f,90f,145f,95f,142f,103f,132f,115f,122f,125f,115f,132f,112f,140f,108f,144f,105f,138f,107f,125f,109f,110f,104f,102f,99f,95f,101f,88f),
            floatArrayOf(170f,54f,171f,47f,178f,46f,175f,42f,182f,39f,188f,36f,190f,33f,185f,30f,185f,28f,192f,24f,200f,20f,208f,19f,220f,22f,225f,24f,240f,22f,260f,17f,280f,13f,300f,17f,320f,18f,340f,20f,360f,22f,360f,25f,350f,30f,340f,32f,336f,39f,320f,36f,315f,46f,308f,52f,306f,55f,302f,60f,300f,66f,290f,70f,288f,78f,285f,81f,280f,84f,279f,77f,277f,74f,272f,69f,268f,68f,260f,75f,257f,82f,252f,70f,246f,68f,237f,65f,228f,62f,216f,54f,210f,49f,206f,50f,202f,53f,198f,50f,195f,52f,193f,47f,188f,46f,182f,47f,177f,53f),
            floatArrayOf(216f,60f,224f,77f,232f,75f,238f,68f,236f,64f,230f,61f,228f,60f,216f,56f),
            floatArrayOf(163f,69f,170f,60f,174f,54f,190f,53f,200f,58f,212f,59f,215f,62f,223f,78f,231f,78f,220f,92f,220f,105f,215f,115f,207f,124f,198f,125f,192f,108f,193f,95f,188f,86f,172f,85f,163f,76f),
            floatArrayOf(294f,112f,302f,107f,310f,102f,317f,102f,322f,101f,326f,109f,333f,115f,331f,124f,325f,129f,318f,125f,310f,122f,295f,124f),
            floatArrayOf(174f,40f,182f,39f,180f,36f,177f,32f,174f,32f,175f,35f),
            floatArrayOf(310f,59f,315f,56f,321f,54f,322f,49f,319f,45f,319f,50f,315f,55f),
            floatArrayOf(275f,85f,286f,96f,295f,98f,300f,100f,305f,98f,298f,94f,290f,91f,284f,87f),
            floatArrayOf(289f,89f,297f,83f,299f,89f,296f,94f,290f,93f),
            floatArrayOf(311f,91f,321f,93f,330f,100f,321f,99f,314f,94f),
            floatArrayOf(224f,115f,230f,105f,229f,102f,224f,107f),
            floatArrayOf(156f,26f,166f,26f,165f,24f,158f,24f),
        )

        /** The land dots, sampled once for the whole process. */
        private val DOTS: FloatArray by lazy {
            val out = ArrayList<Float>(4000)
            var y = TOP + STEP / 2
            while (y < TOP + SPAN_Y) {
                var x = STEP / 2
                while (x < 360f) {
                    if (LAND.any { inside(it, x, y) }) { out.add(x); out.add(y) }
                    x += STEP
                }
                y += STEP
            }
            out.toFloatArray()
        }

        private fun inside(poly: FloatArray, x: Float, y: Float): Boolean {
            var c = false
            var j = poly.size - 2
            var i = 0
            while (i < poly.size) {
                val xi = poly[i]; val yi = poly[i + 1]; val xj = poly[j]; val yj = poly[j + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
                j = i; i += 2
            }
            return c
        }

        private fun mx(p: VpnGeo.Place) = (p.lon + 180).toFloat()
        private fun my(p: VpnGeo.Place) = (90 - p.lat).toFloat()
    }

    // ---- colors (set by the screen from its theme) ----
    var landColor = 0x55FFFFFF
    var accent = 0xFF8B6CF0.toInt()
    var okColor = 0xFF2BC8A4.toInt()
    var labelBg = 0xE60F131A.toInt()
    var labelFg = 0xFFE8ECF3.toInt()

    private val density = resources.displayMetrics.density
    private val landPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(3 * density, 4 * density), 0f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f * density; isFakeBoldText = true
    }
    private val arc = Path()
    private val pill = RectF()

    // ---- content ----
    private var home: VpnGeo.Place? = null
    private var homeLabel = ""
    private var target: VpnGeo.Place? = null
    private var targetLabel = ""
    private var servers: List<VpnGeo.Place> = emptyList()
    private var phase = IDLE

    // ---- camera: zoom k around (cx, cy), map units ----
    private var k = 1f; private var cx = 180f; private var cy = TOP + SPAN_Y / 2
    private var camAnim: ValueAnimator? = null
    private var flight = 0f              // 0 = at you, 1 = at the server
    private var flightAnim: ValueAnimator? = null
    private var pulse = 0f
    private var pulseAnim: ValueAnimator? = null

    fun setPlaces(home: VpnGeo.Place?, homeLabel: String, target: VpnGeo.Place?, targetLabel: String,
                  servers: List<VpnGeo.Place>) {
        val moved = target != this.target || home != this.home
        this.home = home; this.homeLabel = homeLabel
        this.target = target; this.targetLabel = targetLabel
        this.servers = servers
        if (moved) moveCamera(animate = isLaidOut)
        invalidate()
    }

    fun setPhase(p: Int) {
        if (p == phase) return
        val was = phase
        phase = p
        moveCamera(animate = isLaidOut)
        flightAnim?.cancel()
        if (p == CONNECTED && was != CONNECTED && isLaidOut) {
            flightAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900
                startDelay = if (was == IDLE) 700 else 0   // the zoom goes first
                interpolator = PathInterpolator(0.45f, 0f, 0.2f, 1f)
                addUpdateListener { flight = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            flight = if (p == CONNECTED) 1f else 0f
        }
        syncPulse()
        invalidate()
    }

    /** Where the camera should be for the current phase and places. */
    private fun moveCamera(animate: Boolean) {
        val h = home; val t = target
        var gk = 1f; var gx = 180f; var gy = TOP + SPAN_Y / 2
        if (phase != IDLE && h != null && t != null && width > 0) {
            gx = (mx(h) + mx(t)) / 2; gy = (my(h) + my(t)) / 2
            // v1.9.23 (user: «после подключения карта увеличивается и ничего не
            // видно»): a WARP-style exit sits next to you, the distance was ~0 and
            // the camera dove to its 6x limit. Never closer than a region's view.
            val dist = max(hypot(mx(h) - mx(t), my(h) - my(t)), MIN_SPAN)
            gk = (width * 0.5f / (dist * baseScale())).coerceIn(1f, MAX_ZOOM)
        } else if (phase != IDLE && t != null) {
            gx = mx(t); gy = my(t); gk = MAX_ZOOM
        }
        camAnim?.cancel()
        if (!animate) { k = gk; cx = gx; cy = gy; invalidate(); return }
        val k0 = k; val x0 = cx; val y0 = cy
        camAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                k = k0 + (gk - k0) * f; cx = x0 + (gx - x0) * f; cy = y0 + (gy - y0) * f
                invalidate()
            }
            start()
        }
    }

    private fun syncPulse() {
        val want = isAttachedToWindow && phase != IDLE
        if (want && pulseAnim == null) {
            pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1400; repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
                start()
            }
        } else if (!want) { pulseAnim?.cancel(); pulseAnim = null; pulse = 0f }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); syncPulse() }
    override fun onDetachedFromWindow() {
        camAnim?.cancel(); flightAnim?.cancel(); pulseAnim?.cancel(); pulseAnim = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { moveCamera(animate = false) }

    private fun baseScale(): Float = min(width / 360f, height / SPAN_Y)
    private fun sx(x: Float) = (x - cx) * baseScale() * k + width / 2f
    private fun sy(y: Float) = (y - cy) * baseScale() * k + height / 2f

    override fun onDraw(c: Canvas) {
        val s = baseScale()
        if (s <= 0f) return
        // land
        c.save()
        c.translate(width / 2f, height / 2f)
        c.scale(s * k, s * k)
        c.translate(-cx, -cy)
        landPaint.color = landColor
        // dots keep their on-screen size as the camera zooms (they used to swell into discs)
        landPaint.strokeWidth = 1.7f * min(k, 1.4f) / k
        c.drawPoints(DOTS, landPaint)
        c.restore()

        // servers
        fill.color = okColor
        for (p in servers) {
            fill.alpha = 150
            c.drawCircle(sx(mx(p)), sy(my(p)), 2.2f * density, fill)
        }
        fill.alpha = 255

        val h = home; val t = target
        val hx = h?.let { sx(mx(it)) }; val hy = h?.let { sy(my(it)) }
        val tx = t?.let { sx(mx(it)) }; val ty = t?.let { sy(my(it)) }

        val near = hx != null && hy != null && tx != null && ty != null &&
            h != null && t != null && hypot(mx(h) - mx(t), my(h) - my(t)) < NEAR

        // the route
        if (phase != IDLE && !near && hx != null && hy != null && tx != null && ty != null) {
            val d = hypot(tx - hx, ty - hy)
            val qx = (hx + tx) / 2; val qy = min(hy, ty) - d * 0.3f
            arc.reset(); arc.moveTo(hx, hy); arc.quadTo(qx, qy, tx, ty)
            arcPaint.color = okColor
            c.drawPath(arc, arcPaint)

            // the travelling point (quadratic bezier at `flight`)
            val f = flight; val u = 1 - f
            val px = u * u * hx + 2 * u * f * qx + f * f * tx
            val py = u * u * hy + 2 * u * f * qy + f * f * ty
            val ring = (6 + 10 * pulse) * density
            fill.color = okColor
            fill.alpha = ((1 - pulse) * 110).toInt()
            c.drawCircle(px, py, ring, fill)
            fill.alpha = 255
            c.drawCircle(px, py, 6 * density, fill)
        }

        // an exit right next to you: one pulsing point, no flight
        if (phase != IDLE && near && tx != null && ty != null) {
            val ring = (6 + 10 * pulse) * density
            fill.color = okColor
            fill.alpha = ((1 - pulse) * 110).toInt()
            c.drawCircle(tx, ty, ring, fill)
            fill.alpha = 255
        }

        // you
        if (hx != null && hy != null) {
            fill.color = 0xFFFFFFFF.toInt(); c.drawCircle(hx, hy, 6 * density, fill)
            fill.color = accent; c.drawCircle(hx, hy, 4.2f * density, fill)
            if (homeLabel.isNotEmpty() && !(near && phase == CONNECTED)) label(c, homeLabel, hx, hy + 18 * density, labelBg, labelFg)
        }
        // the server's name once arrived
        if (phase == CONNECTED && (flight > 0.95f || near) && tx != null && ty != null && targetLabel.isNotEmpty()) {
            label(c, targetLabel, tx, ty - 22 * density, okColor, 0xFFFFFFFF.toInt())
        }
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, bg: Int, fg: Int) {
        val w = text.measureText(s)
        val padH = 8 * density; val h = 20 * density
        var l = x - w / 2 - padH
        l = l.coerceIn(4 * density, width - w - 2 * padH - 4 * density)
        pill.set(l, y - h / 2, l + w + 2 * padH, y + h / 2)
        fill.color = bg
        c.drawRoundRect(pill, h / 2, h / 2, fill)
        text.color = fg
        c.drawText(s, pill.left + padH, y + text.textSize * 0.36f, text)
    }
}
