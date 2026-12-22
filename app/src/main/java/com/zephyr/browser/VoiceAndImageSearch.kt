package com.zephyr.browser

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.flow.first

/** Search by voice and by picture. */
internal class VoiceAndImageSearch(private val activity: MainActivity) {

    /**
     * Voice input on Android is a RecognitionService, and a de-Googled phone has
     * none — the intent simply has nobody to answer it, which is why the button
     * only ever produced "unavailable". So the system recogniser is now the
     * FIRST choice, not the only one: without it, the microphone is recorded
     * here and transcribed by the user's own AI provider (see [AiVoice]).
     */
    fun startVoiceSearch() {
        if (useSystemRecogniser()) {
            try {
                val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.voice_search))
                }
                activity.startActivityForResult(i, MainActivity.VOICE_RC)
                return
            } catch (_: Exception) { /* fall through to the on-device route */ }
        }
        voiceWithoutSystem(R.string.voice_search, MainActivity.VOICE_RC) { text ->
            activity.loadInCurrentTab(Urls.normalize(text) { s -> SearchEngines.searchUrl(Prefs.engineId, s) })
        }
    }

    /**
     * Is the Google/system recogniser the one to use?
     *
     * It is the default wherever it exists — it is the best recogniser on the
     * phone and costs nothing — but a user who does not want to talk to Google
     * can now pin a different engine in Settings, and a user without Google
     * services falls through to the on-device model instead of a dead button.
     */
    fun useSystemRecogniser(): Boolean =
        Prefs.voiceEngine != "offline" && Prefs.voiceEngine != "cloud" &&
            com.zephyr.browser.ai.AiVoice.systemAvailable(activity)

    /**
     * Everything after the system recogniser: the downloaded offline model
     * first (no network, no account), then transcription through the user's
     * own AI provider, and if neither is set up, a dialog that says so and
     * opens the screen where it is fixed.
     *
     * Shared by the URL bar and the assistant composer so the two buttons can
     * never drift apart again — which they did once already.
     */
    fun voiceWithoutSystem(titleRes: Int, rc: Int, onText: (String) -> Unit) {
        val offlineReady = Prefs.voiceEngine != "system" && Prefs.voiceEngine != "cloud" &&
            com.zephyr.browser.ai.AiVosk.ready(activity)
        val cloudReady = Prefs.voiceEngine != "offline" &&
            com.zephyr.browser.ai.AiVoice.cloudReady()

        if (!offlineReady && !cloudReady) {
            ZDialogBuilder(activity)
                .setTitle(titleRes)
                .setMessage(R.string.voice_setup_msg)
                .setPositiveButton(R.string.ok) { _, _ ->
                    activity.startActivity(Intent(activity, com.zephyr.browser.settings.SettingsActivity::class.java)
                        .putExtra("screen", "ai"))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // re-entering through the grant callback lands in this same branch
            if (rc == MainActivity.AI_VOICE_RC) activity.files.pendingAiVoice = onText
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), rc)
            return
        }
        if (offlineReady) com.zephyr.browser.ai.AiVosk.listen(activity, onText)
        else com.zephyr.browser.ai.AiVoice.listen(activity, onText)
    }

    fun openImageSearch(engineId: String) {
        val engine = SearchEngines.byId(engineId)
        activity.navigate(engine.imageSearchUrl)
    }
}
