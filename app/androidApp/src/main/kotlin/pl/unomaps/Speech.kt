package pl.unomaps

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource

// Places searched for aloud. The phone's own speech app listens and gives back words: this one never hears anything, and
// needs no leave to use the microphone.

private fun listening(language: String, prompt: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
    .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    // It opens over the app, which has not been left: no floating pill or small window for it.
    .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)

private fun Context.listens() =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(packageManager) != null

/** The first thing heard that has any words in it. */
fun heardWords(heard: List<String?>?): String? = heard?.firstNotNullOfOrNull { it?.trim()?.ifEmpty { null } }

/** What a microphone button does. Null on a phone with nothing to turn speech into words. */
@Composable
fun rememberListening(hint: Int, onWords: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    if (!remember { context.listens() }) return null
    val search by rememberUpdatedState(onWords)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        if (answer.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        heardWords(answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))?.let { search(it) }
    }
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val prompt = stringResource(hint)
    return {
        try {
            launcher.launch(listening(language, prompt))
        } catch (gone: ActivityNotFoundException) {
            Log.w("unoMaps", "nothing to listen with", gone)
            Toast.makeText(context, R.string.speak_cannot, Toast.LENGTH_SHORT).show()
        }
    }
}

/** The microphone of a search field. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpeakButton(hint: Int, onPress: () -> Unit = {}, onWords: (String) -> Unit) {
    val listen = rememberListening(hint, onWords) ?: return
    IconButton(onClick = { onPress(); listen() }, shapes = IconButtonDefaults.shapes()) {
        Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.speak_search))
    }
}
