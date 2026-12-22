/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import androidx.core.content.edit
import org.fcitx.fcitx5.android.utils.WeakHashSet
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

abstract class ManagedPreference<T : Any>(
    val sharedPreferences: SharedPreferences,
    val key: String,
    val defaultValue: T,
) : ReadWriteProperty<Any?, T> {

    interface StringLikeCodec<T : Any> {
        fun encode(x: T): String = x.toString()
        fun decode(raw: String): T?
    }

    fun interface OnChangeListener<in T : Any> {
        fun onChange(key: String, value: T)
    }

    abstract fun setValue(value: T)

    abstract fun getValue(): T

    abstract fun putValueTo(editor: SharedPreferences.Editor)

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = getValue()

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = setValue(value)

    private lateinit var listeners: MutableSet<OnChangeListener<T>>

    /**
     * **WARN:** No anonymous listeners, please **KEEP** the reference!
     *
     * You may need to reference the listener once outside of it's container's constructor,
     * to prevent R8 from removing the field;
     * or simply mark the listener with [@Keep][androidx.annotation.Keep] .
     */
    fun registerOnChangeListener(listener: OnChangeListener<T>) {
        if (!::listeners.isInitialized) {
            listeners = WeakHashSet()
        }
        listeners.add(listener)
    }

    fun unregisterOnChangeListener(listener: OnChangeListener<T>) {
        if (!::listeners.isInitialized || listeners.isEmpty()) return
        listeners.remove(listener)
    }

    open fun invalidateCache() {}

    fun fireChange() {
        invalidateCache()
        if (!::listeners.isInitialized || listeners.isEmpty()) return
        val newValue = getValue()
        listeners.forEach { it.onChange(key, newValue) }
    }

    class PBool(sharedPreferences: SharedPreferences, key: String, defaultValue: Boolean) :
        ManagedPreference<Boolean>(sharedPreferences, key, defaultValue) {

        @Volatile
        private var cached: Boolean? = null

        override fun invalidateCache() {
            cached = null
        }

        override fun setValue(value: Boolean) {
            cached = value
            sharedPreferences.edit { putBoolean(key, value) }
        }

        override fun getValue(): Boolean {
            cached?.let { return it }
            val v = try {
                sharedPreferences.getBoolean(key, defaultValue)
            } catch (e: Exception) {
                setValue(defaultValue)
                defaultValue
            }
            cached = v
            return v
        }

        override fun putValueTo(editor: SharedPreferences.Editor) {
            editor.putBoolean(key, getValue())
        }
    }

    class PString(sharedPreferences: SharedPreferences, key: String, defaultValue: String) :
        ManagedPreference<String>(sharedPreferences, key, defaultValue) {

        @Volatile
        private var cached: String? = null

        override fun invalidateCache() {
            cached = null
        }

        override fun setValue(value: String) {
            cached = value
            sharedPreferences.edit { putString(key, value) }
        }

        override fun getValue(): String {
            cached?.let { return it }
            val v = try {
                sharedPreferences.getString(key, defaultValue)!!
            } catch (e: Exception) {
                setValue(defaultValue)
                defaultValue
            }
            cached = v
            return v
        }

        override fun putValueTo(editor: SharedPreferences.Editor) {
            editor.putString(key, getValue())
        }
    }

    class PStringLike<T : Any>(
        sharedPreferences: SharedPreferences,
        key: String,
        defaultValue: T,
        private val codec: StringLikeCodec<T>
    ) : ManagedPreference<T>(sharedPreferences, key, defaultValue) {

        @Volatile
        private var cached: T? = null

        override fun invalidateCache() {
            cached = null
        }

        override fun setValue(value: T) {
            cached = value
            sharedPreferences.edit { putString(key, codec.encode(value)) }
        }

        override fun getValue(): T {
            cached?.let { return it }
            val v = try {
                sharedPreferences.getString(key, null)?.let {
                    codec.decode(it)
                } ?: defaultValue
            } catch (e: Exception) {
                setValue(defaultValue)
                defaultValue
            }
            cached = v
            return v
        }

        override fun putValueTo(editor: SharedPreferences.Editor) {
            editor.putString(key, codec.encode(getValue()))
        }
    }


    class PInt(sharedPreferences: SharedPreferences, key: String, defaultValue: Int) :
        ManagedPreference<Int>(sharedPreferences, key, defaultValue) {

        @Volatile
        private var cached: Int? = null

        override fun invalidateCache() {
            cached = null
        }

        override fun setValue(value: Int) {
            cached = value
            sharedPreferences.edit { putInt(key, value) }
        }

        override fun getValue(): Int {
            cached?.let { return it }
            val v = try {
                sharedPreferences.getInt(key, defaultValue)
            } catch (e: Exception) {
                setValue(defaultValue)
                defaultValue
            }
            cached = v
            return v
        }

        override fun putValueTo(editor: SharedPreferences.Editor) {
            editor.putInt(key, getValue())
        }
    }

    class PFloat(sharedPreferences: SharedPreferences, key: String, defaultValue: Float) :
        ManagedPreference<Float>(sharedPreferences, key, defaultValue) {

        @Volatile
        private var cached: Float? = null

        override fun invalidateCache() {
            cached = null
        }

        override fun setValue(value: Float) {
            cached = value
            sharedPreferences.edit { putFloat(key, value) }
        }

        override fun getValue(): Float {
            cached?.let { return it }
            val v = try {
                sharedPreferences.getFloat(key, defaultValue)
            } catch (e: Exception) {
                setValue(defaultValue)
                defaultValue
            }
            cached = v
            return v
        }

        override fun putValueTo(editor: SharedPreferences.Editor) {
            editor.putFloat(key, getValue())
        }
    }

}

