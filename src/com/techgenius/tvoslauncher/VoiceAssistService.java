package com.techgenius.tvoslauncher;

import android.service.voice.VoiceInteractionService;

/**
 * Registers tvOS Launcher as a Digital Assistant. Once it is the TV's assistant, the remote's
 * mic / assistant button is delivered to {@link VoiceAssistSession}, which opens the launcher's
 * own voice search instead of Google Assistant.
 */
public class VoiceAssistService extends VoiceInteractionService {
}
