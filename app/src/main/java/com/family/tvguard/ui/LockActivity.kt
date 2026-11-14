package com.family.tvguard.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.family.tvguard.R
import com.family.tvguard.TvGuardApp
import com.family.tvguard.data.GuardPrefs
import com.family.tvguard.data.QuizQuestion
import com.family.tvguard.service.GuardService
import com.family.tvguard.service.KeepAliveScheduler
import com.family.tvguard.util.PanelPower

/**
 * Fullscreen lock. M2 quiz is D-pad friendly: arrows move focus, OK/Enter selects.
 * Focus highlight uses both android focus + selected + slight scale for TV remotes.
 */
class LockActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: GuardPrefs
    private var currentQuiz: QuizQuestion? = null
    private var focusedChoice = 0

    private var wasQuizPending = false
    /** First resume after a wake broadcast may run before the panel flag flips. */
    private var allowHiddenWake = false

    private val refresh = object : Runnable {
        override fun run() {
            if (isFinishing) return
            if (!prefs.isEffectivelyLocked()) {
                finish()
                return
            }
            val quizNow = prefs.quizPending
            if (quizNow != wasQuizPending) {
                wasQuizPending = quizNow
                updateUi(requestQuizFocus = quizNow)
            } else {
                updateStatusOnly()
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = TvGuardApp.instance
        if (!app.ensurePrefs()) {
            finish()
            return
        }
        prefs = app.prefs
        // Alarm / full-screen intent can open this while a parent unlock is active.
        // Close before drawing so an in-flight alarm does not flash the lock UI.
        GuardService.start(this)
        // A user-wake launch (SCREEN_ON / IPO / boot) must stay up even if
        // isInteractive has not flipped yet. A standby alarm must not.
        allowHiddenWake = fromWake() && !PanelPower.isOn(this)
        if (!PanelPower.isOn(this) && !allowHiddenWake) {
            isResumed = false
            KeepAliveScheduler.armForStandby(this)
            finish()
            return
        }
        if (!prefs.isEffectivelyLocked()) {
            finish()
            return
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        setContentView(R.layout.activity_lock)
        enterImmersive()

        val btnPin = findViewById<Button>(R.id.btnPin)
        btnPin.setOnClickListener {
            val pin = findViewById<EditText>(R.id.pinInput).text?.toString().orEmpty()
            if (prefs.verifyPin(pin)) {
                val hours = prefs.defaultUnlockHours
                prefs.unlockHours(hours)
                Toast.makeText(this, "已解锁 ${hours} 小时", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                Toast.makeText(this, "PIN 错误", Toast.LENGTH_SHORT).show()
            }
        }
        btnPin.setOnFocusChangeListener { v, hasFocus ->
            applyFocusVisual(v, hasFocus)
        }

        val choiceIds = listOf(R.id.btnChoice0, R.id.btnChoice1, R.id.btnChoice2, R.id.btnChoice3)
        choiceIds.forEachIndexed { index, id ->
            val btn = findViewById<Button>(id)
            // Ensure custom selector is not overridden by AppCompat tint
            btn.backgroundTintList = null
            btn.setOnClickListener { onQuizChoice(index) }
            btn.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) focusedChoice = index
                applyFocusVisual(v, hasFocus)
                // Keep selected in sync so highlight stays visible even if focus blips
                choiceIds.forEachIndexed { i, cid ->
                    findViewById<Button>(cid).isSelected = hasFocus && i == index
                }
            }
        }

        updateUi(requestQuizFocus = true)
    }

    private fun applyFocusVisual(v: View, hasFocus: Boolean) {
        val scale = if (hasFocus) 1.08f else 1.0f
        v.animate().scaleX(scale).scaleY(scale).setDuration(120L).start()
        v.isSelected = hasFocus
        v.invalidate()
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized) {
            finish()
            return
        }
        if (!PanelPower.isOn(this) && !allowHiddenWake) {
            isResumed = false
            finish()
            return
        }
        allowHiddenWake = false
        isResumed = true
        enterImmersive()
        if (!prefs.isEffectivelyLocked()) {
            isResumed = false
            finish()
            return
        }
        wasQuizPending = prefs.quizPending
        updateUi(requestQuizFocus = prefs.quizPending)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
        if (prefs.quizPending) {
            handler.post { focusChoice(focusedChoice) }
        }
    }

    override fun onPause() {
        isResumed = false
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::prefs.isInitialized) return
        if (hasFocus) {
            enterImmersive()
            if (prefs.quizPending) focusChoice(focusedChoice)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // stay on lock
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (prefs.quizPending) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    focusChoice(if (focusedChoice < 2) focusedChoice + 2 else focusedChoice - 2)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    focusChoice(if (focusedChoice < 2) focusedChoice + 2 else focusedChoice - 2)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    focusChoice(if (focusedChoice % 2 == 0) focusedChoice + 1 else focusedChoice - 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    focusChoice(if (focusedChoice % 2 == 0) focusedChoice + 1 else focusedChoice - 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> {
                    onQuizChoice(focusedChoice)
                    return true
                }
                KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> { onQuizChoice(0); return true }
                KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> { onQuizChoice(1); return true }
                KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> { onQuizChoice(2); return true }
                KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> { onQuizChoice(3); return true }
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_ESCAPE -> return true
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE -> true
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun focusChoice(index: Int) {
        focusedChoice = index.coerceIn(0, 3)
        val ids = listOf(R.id.btnChoice0, R.id.btnChoice1, R.id.btnChoice2, R.id.btnChoice3)
        ids.forEachIndexed { i, id ->
            val b = findViewById<Button>(id)
            b.isSelected = i == focusedChoice
            if (i != focusedChoice) {
                b.scaleX = 1f
                b.scaleY = 1f
            }
        }
        val btn = findViewById<Button>(ids[focusedChoice])
        btn.isFocusable = true
        btn.isFocusableInTouchMode = true
        btn.requestFocus()
        applyFocusVisual(btn, true)
    }

    private fun onQuizChoice(index: Int) {
        if (!prefs.quizPending) return
        val ok = prefs.submitQuizAnswer(index)
        if (ok) {
            Toast.makeText(this, "答对了，继续看吧", Toast.LENGTH_SHORT).show()
            finish()
        } else {
            Toast.makeText(this, "不对，再试一次", Toast.LENGTH_SHORT).show()
            focusedChoice = 0
            updateUi(requestQuizFocus = true)
        }
    }

    /**
     * Quota lock (GuardService calls lockNow when remaining quota is 0 and quiz is not pending).
     * Answering a quiz cannot unlock this state — copy must not say otherwise.
     */
    private fun isQuotaExhaustedLock(): Boolean =
        !prefs.quizPending && prefs.remainingQuotaMs() <= 0L

    private fun updateUi(requestQuizFocus: Boolean) {
        val quizMode = prefs.quizPending
        val quotaLock = isQuotaExhaustedLock()
        val title = findViewById<TextView>(R.id.title)
        val subtitle = findViewById<TextView>(R.id.subtitle)
        val quizPanel = findViewById<LinearLayout>(R.id.quizPanel)
        val pinRow = findViewById<LinearLayout>(R.id.pinRow)
        val pinInput = findViewById<EditText>(R.id.pinInput)
        val tokenHint = findViewById<TextView>(R.id.tokenHint)

        if (quizMode) {
            title.text = "答题解锁"
            subtitle.text = "黄框高亮当前选项；方向键移动，确认键作答（也可按 1–4）"
            tokenHint.setText(R.string.lock_token_hint_quiz)
            quizPanel.visibility = View.VISIBLE
            pinInput.isFocusable = true
            pinInput.isFocusableInTouchMode = true
            currentQuiz = prefs.ensureQuizSelected()
            val q = currentQuiz!!
            findViewById<TextView>(R.id.quizPrompt).text = q.prompt
            val btns = listOf(
                findViewById<Button>(R.id.btnChoice0),
                findViewById<Button>(R.id.btnChoice1),
                findViewById<Button>(R.id.btnChoice2),
                findViewById<Button>(R.id.btnChoice3),
            )
            q.choices.forEachIndexed { i, text ->
                btns[i].text = "${'A' + i}. $text"
                btns[i].visibility = View.VISIBLE
                btns[i].isFocusable = true
                btns[i].isFocusableInTouchMode = true
                btns[i].backgroundTintList = null
            }
            if (requestQuizFocus) {
                handler.post { focusChoice(focusedChoice) }
            }
        } else if (quotaLock) {
            title.setText(R.string.lock_title_quota)
            subtitle.setText(R.string.lock_hint_quota)
            tokenHint.text = ""
            quizPanel.visibility = View.GONE
        } else {
            title.setText(R.string.lock_title)
            subtitle.setText(R.string.lock_hint)
            tokenHint.text = ""
            quizPanel.visibility = View.GONE
        }

        pinRow.visibility = View.VISIBLE
        updateStatusOnly()
    }

    private fun updateStatusOnly() {
        val usedMin = prefs.dailyUsedMs / 60_000.0
        val quotaMin = prefs.dailyQuotaMinutes.toDouble()
        val status = findViewById<TextView>(R.id.statusLine)
        status.text = when {
            prefs.quizPending -> getString(R.string.lock_status_quiz, usedMin, quotaMin)
            isQuotaExhaustedLock() -> getString(R.string.lock_status_quota, usedMin, quotaMin)
            else -> getString(R.string.lock_status_locked, usedMin, quotaMin)
        }
    }

    private fun fromWake(): Boolean =
        intent?.getBooleanExtra(EXTRA_FROM_WAKE, false) == true

    private fun enterImmersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN)
    }

    companion object {
        /**
         * True while the lock UI is in the foreground.
         * IPO can freeze the process without onPause, so callers must [clearResumed]
         * on every screen-off. Otherwise the next wake thinks the lock is already up.
         */
        @Volatile
        var isResumed: Boolean = false
            private set

        fun clearResumed() {
            isResumed = false
        }

        const val EXTRA_FROM_WAKE = "fromWake"

        fun intent(ctx: android.content.Context, fromWake: Boolean = false) =
            android.content.Intent(ctx, LockActivity::class.java).apply {
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION
                )
                if (fromWake) putExtra(EXTRA_FROM_WAKE, true)
            }
    }
}