package com.zephyr.browser

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.flow.first

/** Files, photos and dictation asked for by a page or by the AI chat. */
internal class FilePicker(private val activity: MainActivity) {

    var fileCallback: ValueCallback<Array<Uri>>? = null
    var cameraFile: File? = null

    fun chooseFile(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams?) {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        val intents = mutableListOf<Intent>()
        // gallery/documents
        Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*", "audio/*", "application/pdf", "text/*"))
        }.let { intents.add(it) }
        // camera capture
        try {
            cameraFile = File(activity.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", cameraFile!!)
            Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                clipData = ClipData.newRawUri("photo", uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.let { intents.add(it) }
        } catch (_: Exception) {}
        val chooser = Intent.createChooser(intents.removeAt(0), activity.getString(R.string.choose_file))
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, intents.toTypedArray())
        try {
            activity.startActivityForResult(chooser, MainActivity.FILE_RC)
        } catch (_: Exception) {
            fileCallback = null
        }
    }

    // AI chat attachments ----------------

    /** Set by the AI chat sheet right before it opens the system picker. */
    var aiAttachCallback: ((List<Uri>) -> Unit)? = null

    /** Open the system picker for the AI chat: images only, or any document. */
    /**
     * The camera as an input to the assistant.
     *
     * Asks for the permission first when it is missing, because CameraX simply
     * shows a black preview otherwise and the user is left guessing.
     */
    fun openAiCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.CAMERA), MainActivity.CAMERA_AI_RC)
            return
        }
        try {
            activity.startActivity(Intent(activity, com.zephyr.browser.ui.CameraAiActivity::class.java))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.cam_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun pickAiAttachment(imagesOnly: Boolean, onPicked: (List<Uri>) -> Unit) {
        aiAttachCallback = onPicked

        // ACTION_OPEN_DOCUMENT speaks only to document providers, which is why
        // it showed a file tree and no gallery. For pictures the right verb is
        // GET_CONTENT through a chooser: the gallery, the photo apps and the
        // file browser all offer themselves, and the user picks the one they
        // think in.
        if (imagesOnly) {
            val get = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            try {
                activity.startActivityForResult(
                    Intent.createChooser(get, activity.getString(R.string.ai_attach_photo)),
                    MainActivity.AI_ATTACH_RC
                )
                return
            } catch (_: Exception) {
                // fall through to the document picker below
            }
        }

        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (imagesOnly) "image/*" else "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // . "image/*" was in this list, so the document picker offered
            // the whole gallery. Documents are documents; photos have their
            // own entry in the menu.
            if (!imagesOnly) putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "text/*", "application/pdf", "application/json",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/zip", "application/xml", "text/csv"
                )
            )
        }
        try {
            activity.startActivityForResult(i, MainActivity.AI_ATTACH_RC)
        } catch (_: Exception) {
            aiAttachCallback = null
            Toast.makeText(activity, R.string.choose_file, Toast.LENGTH_SHORT).show()
        }
    }

    /** Dictate straight into the AI chat composer. */
    var aiVoiceCallback: ((String) -> Unit)? = null

    /**
     * There were. Gave [startVoiceSearch] a fallback for phones without
     * Google's recogniser — record here, transcribe through the user's own AI
     * provider — and this one, written earlier and living a few lines away,
     * never got it. Fixing one button and not looking for the other was my
     * oversight; both now take the same route.
     */
    fun startAiVoiceInput(onText: (String) -> Unit) {
        if (activity.voice.useSystemRecogniser()) {
            aiVoiceCallback = onText
            try {
                activity.startActivityForResult(
                    Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.ai_voice))
                    }, MainActivity.AI_VOICE_RC
                )
                return
            } catch (_: Exception) {
                aiVoiceCallback = null
            }
        }
        activity.voice.voiceWithoutSystem(R.string.ai_voice, MainActivity.AI_VOICE_RC, onText)
    }

    /** Set while the microphone permission dialog is up for the AI composer. */
    var pendingAiVoice: ((String) -> Unit)? = null
}
