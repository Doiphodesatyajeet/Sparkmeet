package com.example.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.R
import com.example.data.model.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object WelcomeCardGenerator {

    const val APP_NAME = "Matang Connect"
    const val TAGLINE = "आपला समाज, आपली ओळख"
    const val COMMUNITY_MESSAGE = "समाज से जुड़ें, आगे बढ़ें!"
    const val CTA_LABEL = "Join Matang Connect"
    const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.aistudio.sparkmeet.app"

    private const val CARD_WIDTH = 1080
    private const val CARD_HEIGHT = 1350
    private const val CACHE_DIR_NAME = "welcome_cards"
    private const val CARD_FILE_NAME = "matang_connect_welcome_card.png"

    fun buildWelcomeShareMessage(profile: UserProfile): String {
        val fullName = profile.displayName
        val handle = profile.displayHandle
        return buildString {
            appendLine("$fullName ($handle) just joined $APP_NAME!")
            appendLine("$APP_NAME — $TAGLINE")
            appendLine(COMMUNITY_MESSAGE)
            appendLine()
            appendLine("$CTA_LABEL:")
            append(PLAY_STORE_URL)
        }
    }

    suspend fun loadProfileAvatarBitmap(context: Context, photoUrl: String): Bitmap? {
        if (photoUrl.isBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val loader = ImageLoader(context)
                val request = ImageRequest.Builder(context)
                    .data(photoUrl)
                    .allowHardware(false)
                    .size(512)
                    .build()
                val result = loader.execute(request) as? SuccessResult ?: return@runCatching null
                val drawable = result.drawable
                if (drawable is BitmapDrawable && drawable.bitmap != null) {
                    drawable.bitmap
                } else {
                    val w = drawable.intrinsicWidth.coerceAtLeast(256)
                    val h = drawable.intrinsicHeight.coerceAtLeast(256)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                        val c = Canvas(bmp)
                        drawable.setBounds(0, 0, c.width, c.height)
                        drawable.draw(c)
                    }
                }
            }.getOrNull()
        }
    }

    fun renderWelcomeCardBitmap(
        context: Context,
        profile: UserProfile,
        avatarBitmap: Bitmap?
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val purpleDeep = Color.parseColor("#5B21B6")
        val purpleMaster = Color.parseColor("#5D20C3")
        val purpleVibrant = Color.parseColor("#7C3AED")
        val violetAccent = Color.parseColor("#9333EA")
        val lavenderSurface = Color.parseColor("#F7F4FF")
        val lavenderPill = Color.parseColor("#F3EEFF")
        val lavenderBorder = Color.parseColor("#E3D8F6")
        val inkDark = Color.parseColor("#1A1229")
        val inkSecondary = Color.parseColor("#5E5373")
        val amberAccent = Color.parseColor("#F59E0B")

        // Subtle lavender outer backdrop
        canvas.drawColor(lavenderPill)

        // Elevated white main card
        val cardLeft = 48f
        val cardTop = 48f
        val cardRight = CARD_WIDTH - 48f
        val cardBottom = CARD_HEIGHT - 48f
        val cardRadius = 48f
        val cardRect = RectF(cardLeft, cardTop, cardRight, cardBottom)

        val cardClipPath = Path().apply {
            addRoundRect(cardRect, cardRadius, cardRadius, Path.Direction.CW)
        }

        val cardShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(28f, 0f, 12f, Color.argb(40, 91, 33, 182))
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardShadowPaint)

        canvas.save()
        canvas.clipPath(cardClipPath)

        // White body background
        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRect(cardRect, whitePaint)

        // Top Purple Gradient Header
        val headerHeight = 460f
        val headerBottom = cardTop + headerHeight
        val headerRect = RectF(cardLeft, cardTop, cardRight, headerBottom)
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cardLeft, cardTop,
                cardRight, headerBottom,
                intArrayOf(purpleDeep, purpleMaster, violetAccent),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(headerRect, headerPaint)

        // Decorative subtle translucent circles in purple header
        val decorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(26, 255, 255, 255)
        }
        canvas.drawCircle(cardRight - 60f, cardTop + 80f, 190f, decorPaint)
        canvas.drawCircle(cardLeft + 50f, headerBottom - 40f, 140f, decorPaint)

        // Brand emblem box + "Matang Connect" + Tagline in header
        val badgeSize = 84f
        val brandTopY = cardTop + 78f
        val headerCenterX = CARD_WIDTH / 2f

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(46, 255, 255, 255)
        }
        val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.argb(120, 255, 255, 255)
        }

        val badgeRect = RectF(
            headerCenterX - badgeSize / 2f,
            brandTopY,
            headerCenterX + badgeSize / 2f,
            brandTopY + badgeSize
        )
        canvas.drawRoundRect(badgeRect, 24f, 24f, badgePaint)
        canvas.drawRoundRect(badgeRect, 24f, 24f, badgeStrokePaint)

        ContextCompat.getDrawable(context, R.drawable.img_matang_connect_mark_white)?.let { mark ->
            val pad = 16
            mark.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            mark.setBounds(
                (badgeRect.left + pad).toInt(),
                (badgeRect.top + pad).toInt(),
                (badgeRect.right - pad).toInt(),
                (badgeRect.bottom - pad).toInt()
            )
            mark.draw(canvas)
        }

        val appTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 52f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(APP_NAME, headerCenterX, brandTopY + badgeSize + 64f, appTitlePaint)

        val taglinePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 243, 238, 255)
            textSize = 33f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(TAGLINE, headerCenterX, brandTopY + badgeSize + 114f, taglinePaint)

        // White curve divider overlap cleanly framing the avatar
        val avatarRadius = 128f
        val avatarCenterY = headerBottom

        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = lavenderBorder
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardBorderPaint)
        canvas.restore()

        // Draw Overlapping Centered Avatar Ring & Photo (or Default Purple Avatar)
        val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(20f, 0f, 8f, Color.argb(45, 91, 33, 182))
        }
        canvas.drawCircle(headerCenterX, avatarCenterY, avatarRadius + 12f, outerRingPaint)

        val accentRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = lavenderBorder
        }
        canvas.drawCircle(headerCenterX, avatarCenterY, avatarRadius + 12f, accentRingPaint)

        if (avatarBitmap != null && avatarBitmap.width > 0 && avatarBitmap.height > 0) {
            drawCircularAvatarBitmap(canvas, avatarBitmap, headerCenterX, avatarCenterY, avatarRadius)
        } else {
            drawDefaultPurpleAvatar(canvas, headerCenterX, avatarCenterY, avatarRadius, purpleVibrant, purpleDeep)
        }

        // Welcome Member Pill
        val contentMaxWidth = (cardRight - cardLeft - 112f).toInt()
        var cursorY = avatarCenterY + avatarRadius + 52f

        val memberBadgeText = "WELCOME TO THE COMMUNITY"
        val memberBadgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = amberAccent
            textSize = 24f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(memberBadgeText, headerCenterX, cursorY, memberBadgeTextPaint)
        cursorY += 26f

        // Full Name
        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkDark
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val nameLayout = StaticLayout.Builder
            .obtain(profile.displayName, 0, profile.displayName.length, namePaint, contentMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(headerCenterX - contentMaxWidth / 2f, cursorY)
        nameLayout.draw(canvas)
        canvas.restore()
        cursorY += nameLayout.height + 18f

        // @username pill
        val handleText = profile.displayHandle
        val handlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purpleMaster
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val handleWidth = handlePaint.measureText(handleText)
        val handlePillRect = RectF(
            headerCenterX - handleWidth / 2f - 36f,
            cursorY,
            headerCenterX + handleWidth / 2f + 36f,
            cursorY + 60f
        )
        val handlePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lavenderPill }
        val handlePillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = lavenderBorder
        }
        canvas.drawRoundRect(handlePillRect, 999f, 999f, handlePillPaint)
        canvas.drawRoundRect(handlePillRect, 999f, 999f, handlePillBorder)
        canvas.drawText(
            handleText,
            headerCenterX - handleWidth / 2f,
            cursorY + 41f,
            handlePaint
        )
        cursorY += 96f

        // Community Message Box: "समाज से जुड़ें, आगे बढ़ें!"
        val msgBoxRect = RectF(
            cardLeft + 56f,
            cursorY,
            cardRight - 56f,
            cursorY + 140f
        )
        val msgBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lavenderSurface }
        val msgBoxBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = lavenderBorder
        }
        canvas.drawRoundRect(msgBoxRect, 28f, 28f, msgBoxPaint)
        canvas.drawRoundRect(msgBoxRect, 28f, 28f, msgBoxBorder)

        val communityMsgPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purpleDeep
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(COMMUNITY_MESSAGE, headerCenterX, cursorY + 62f, communityMsgPaint)

        val subMsgPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkSecondary
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "$APP_NAME • $TAGLINE",
            headerCenterX,
            cursorY + 108f,
            subMsgPaint
        )
        cursorY += 174f

        // Call to Action Pill: "Join Matang Connect"
        val ctaRect = RectF(
            cardLeft + 120f,
            cursorY,
            cardRight - 120f,
            cursorY + 84f
        )
        val ctaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                ctaRect.left, ctaRect.top,
                ctaRect.right, ctaRect.bottom,
                purpleMaster,
                purpleVibrant,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(ctaRect, 999f, 999f, ctaPaint)

        val ctaTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(CTA_LABEL, headerCenterX, cursorY + 54f, ctaTextPaint)
        cursorY += 108f

        // Official Play Store Link
        val linkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkSecondary
            textSize = 23f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val linkLayout = StaticLayout.Builder
            .obtain(PLAY_STORE_URL, 0, PLAY_STORE_URL.length, linkPaint, contentMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
        canvas.save()
        canvas.translate(headerCenterX - contentMaxWidth / 2f, cursorY)
        linkLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }

    private fun drawCircularAvatarBitmap(
        canvas: Canvas,
        source: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float
    ) {
        val diameter = radius * 2f
        val scale = maxOf(diameter / source.width, diameter / source.height)
        val scaledWidth = source.width * scale
        val scaledHeight = source.height * scale
        val left = cx - scaledWidth / 2f
        val top = cy - scaledHeight / 2f
        val dstRect = RectF(left, top, left + scaledWidth, top + scaledHeight)

        val clipPath = Path().apply {
            addCircle(cx, cy, radius, Path.Direction.CW)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
        }
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(source, null, dstRect, paint)
        canvas.restore()
    }

    private fun drawDefaultPurpleAvatar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        purpleLight: Int,
        purpleDark: Int
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purpleDark
            shader = LinearGradient(
                cx - radius, cy - radius,
                cx + radius, cy + radius,
                purpleLight,
                purpleDark,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // Subtle inner white highlight ring
        val innerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(65, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, radius - 10f, innerRing)

        // Clean centered user silhouette matching Material Person icon
        val silhouettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        val headRadius = radius * 0.25f
        canvas.drawCircle(cx, cy - radius * 0.2f, headRadius, silhouettePaint)

        canvas.save()
        val circleClip = Path().apply { addCircle(cx, cy, radius - 6f, Path.Direction.CW) }
        canvas.clipPath(circleClip)
        val shoulderRect = RectF(
            cx - radius * 0.56f,
            cy + radius * 0.14f,
            cx + radius * 0.56f,
            cy + radius * 1.12f
        )
        canvas.drawOval(shoulderRect, silhouettePaint)
        canvas.restore()
    }

    suspend fun saveWelcomeCardPng(context: Context, bitmap: Bitmap): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        val file = File(dir, CARD_FILE_NAME)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.flush()
        }
        file
    }

    fun getShareableCardUri(context: Context, file: File): Uri {
        val authority = "${context.packageName}.fileprovider"
        return FileProvider.getUriForFile(context, authority, file)
    }

    fun buildWelcomeShareChooserIntent(
        context: Context,
        profile: UserProfile,
        cardUri: Uri
    ): Intent {
        val shareText = buildWelcomeShareMessage(profile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, cardUri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            putExtra(Intent.EXTRA_SUBJECT, "$APP_NAME — $TAGLINE")
            clipData = ClipData.newRawUri("Matang Connect Welcome Card", cardUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share your $APP_NAME Welcome Card").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun prepareShareChooserIntent(
        context: Context,
        profile: UserProfile,
        preloadedAvatar: Bitmap? = null
    ): Intent {
        val avatar = preloadedAvatar ?: loadProfileAvatarBitmap(context, profile.primaryPhotoUrl)
        val cardBitmap = withContext(Dispatchers.Default) {
            renderWelcomeCardBitmap(context, profile, avatar)
        }
        val file = saveWelcomeCardPng(context, cardBitmap)
        val contentUri = getShareableCardUri(context, file)
        return buildWelcomeShareChooserIntent(context, profile, contentUri)
    }
}
