package com.kernel.ai.debug.chat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.feature.chat.FollowUpPromptTrial

/**
 * Debug-only (#3401, spike): turns on exactly the named changes to the follow-up prompt. `changes` is a comma list of
 * `name`, `exchange`, `profile`, `greeting` and `lean`, or `off`. Start a new chat afterwards. Explicit component only; DUMP restricts
 * senders to adb shell.
 *
 *   adb -s <serial> shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.chat.FollowUpPromptTrialReceiver --es changes name,exchange
 */
class FollowUpPromptTrialReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val known = FollowUpPromptTrial.choose(intent.getStringExtra("changes").orEmpty())
        Log.i(TAG, "followup_trial set known=$known changes=${FollowUpPromptTrial.label()}")
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
