package com.nuvio.app.core.ui

import com.nuvio.app.features.input.GamepadContext
import com.nuvio.app.features.player.AppShortcutAction
import com.nuvio.app.features.player.AppShortcutsRepository
import com.nuvio.app.features.player.PlayerShortcutsRepository
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.event.KeyEvent
import javax.swing.text.JTextComponent

/**
 * Settings > Keyboard shortcuts > Dismiss, rebound away from Escape: the new key is turned into Escape as it enters
 * the window. Dozens of screens, dialogs, menus and popups close on Escape by checking for Escape themselves, so a
 * rebind used to reach only the few places that asked the shortcut store, and the new key did almost nothing.
 *
 * Escape keeps working as well: no other action can take it (the rebind dialogs use it to cancel), so it never
 * means anything else. The key is left alone while typing in a text field, with Ctrl, Alt or Meta held, while a
 * rebind dialog is listening, and in the player when one of the player's own shortcuts uses the same key (that
 * action wins, as it does for the voice key). The player's HUD does the same for the keys it receives itself
 * ([playerDismissKeyCode], controls.js `dismissRemapEvent`).
 *
 * Installed first among the window's key dispatchers, so every dispatcher after it sees Escape. The key's own
 * events are swallowed and Escape's posted in their place (the event queue keeps them in order); posting, rather
 * than rewriting the event, gives Escape its standard key location even when the bound key is on the number pad.
 * UI thread only.
 */
internal object DismissKeyRemap : KeyEventDispatcher {
    /** The key being turned into Escape, from its press to its release; 0 when none is. */
    private var heldKey = 0

    /** Open rebind dialogs: while one listens, every key must reach it as itself. */
    @Volatile
    var captureDepth = 0

    fun install(): () -> Unit {
        val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focusManager.addKeyEventDispatcher(this)
        return { focusManager.removeKeyEventDispatcher(this) }
    }

    /** The key for the HUD to turn into Escape, or 0 when there is none or a player shortcut owns it. */
    fun playerDismissKeyCode(): Int {
        AppShortcutsRepository.ensureLoaded()
        val key = AppShortcutsRepository.keyCode(AppShortcutAction.DismissOverlay)
        if (key == KeyEvent.VK_ESCAPE) return 0
        return if (PlayerShortcutsRepository.actionForKeyCode(key) == null) key else 0
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.id) {
            KeyEvent.KEY_PRESSED -> {
                // Auto-repeat of a key already being turned into Escape.
                if (heldKey == 0 || event.keyCode != heldKey) {
                    if (!shouldRemap(event)) return false
                    heldKey = event.keyCode
                }
            }
            KeyEvent.KEY_RELEASED -> {
                if (heldKey == 0 || event.keyCode != heldKey) return false
                heldKey = 0
            }
            // The key's character would otherwise type into whatever has focus.
            KeyEvent.KEY_TYPED -> return heldKey != 0
            else -> return false
        }
        event.consume()
        Toolkit.getDefaultToolkit().systemEventQueue.postEvent(
            KeyEvent(
                event.component,
                event.id,
                event.`when`,
                event.modifiersEx,
                KeyEvent.VK_ESCAPE,
                ESCAPE_CHAR,
                KeyEvent.KEY_LOCATION_STANDARD,
            ),
        )
        return true
    }

    private fun shouldRemap(event: KeyEvent): Boolean {
        if (captureDepth > 0) return false
        if (event.isControlDown || event.isAltDown || event.isMetaDown) return false
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.VK_ESCAPE || keyCode == KeyEvent.VK_UNDEFINED) return false
        AppShortcutsRepository.ensureLoaded()
        if (keyCode != AppShortcutsRepository.keyCode(AppShortcutAction.DismissOverlay)) return false
        if (TextInputFocusTracker.active.value) return false
        if (KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner is JTextComponent) return false
        if (GamepadContext.playerActive && PlayerShortcutsRepository.actionForKeyCode(keyCode) != null) return false
        return true
    }

    private const val ESCAPE_CHAR = '\u001b'
}
