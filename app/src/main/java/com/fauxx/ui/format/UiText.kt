package com.fauxx.ui.format

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * Text a view model hands to its screen: a string resource and its arguments, not a finished
 * string. A view model outlives the activity's recreation for a language change, so a finished
 * string stayed in the language it was made in: the LAN Sync screen read "Синхронизация
 * остановлена." on an otherwise English screen (the v0.10.0 rc4 re-check). The screen resolves
 * this when it draws, in the language it is drawn in.
 */
class UiText(@StringRes val res: Int, vararg args: Any) {

    /** The format arguments, in order. */
    val args: List<Any> = args.toList()

    /** In [context]'s language. */
    fun resolve(context: Context): String = context.getString(res, *args.toTypedArray())

    /** In the language the screen is drawn in. */
    @Composable
    fun asString(): String = stringResource(res, *args.toTypedArray())

    override fun equals(other: Any?): Boolean = other is UiText && other.res == res && other.args == args

    override fun hashCode(): Int = 31 * res + args.hashCode()

    override fun toString(): String = "UiText($res, $args)"
}
