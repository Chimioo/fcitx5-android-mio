/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.core.Fcitx
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.learning.LearningNative
import org.fcitx.fcitx5.android.learning.LearningRuntime
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import timber.log.Timber

class FcitxTest {

    private companion object {

        lateinit var fcitx: Fcitx
        // A commit can be followed immediately by a prediction list and a panel update.
        val commits = Channel<FcitxEvent.CommitStringEvent>(Channel.UNLIMITED)
        val scope = MainScope()

        @BeforeClass
        @JvmStatic
        fun setup() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            fcitx = Fcitx(context)

            // forward to our channel for point to point consuming
            fcitx.eventFlow
                .onEach { if (it is FcitxEvent.CommitStringEvent) commits.send(it) }
                .launchIn(scope)
            fcitx.start()

            // wait fcitx started
            runBlocking {
                withTimeout(30_000) { while (!fcitx.isReady) delay(20) }
                fcitx.activate(android.os.Process.myUid(), context.packageName)
                fcitx.setCapFlags(CapabilityFlags.DefaultFlags)
                fcitx.focus()
                fcitx.setEnabledIme(arrayOf("pinyin"))
                fcitx.setGlobalConfig(
                    RawConfig(
                        arrayOf(
                            RawConfig(
                                "Behavior", arrayOf(
                                    RawConfig("ShowInputMethodInformation", false)
                                )
                            )
                        )
                    )
                )
            }
        }

        @AfterClass
        @JvmStatic
        fun cleanup() {
            scope.cancel()
            fcitx.stop()
        }

        private suspend fun sendString(str: String) {
            str.forEach { c ->
                fcitx.sendKey(c)
                delay(50)
            }
        }

        private suspend fun receiveFirstCommitString() =
            withTimeout(5_000) { commits.receive() }

    }

    private var enabledIme: List<String> = listOf()

    @Before
    fun saveEnabledIME() = runBlocking {
        while (commits.tryReceive().isSuccess) { /* discard previous test events */ }
        enabledIme = fcitx.enabledIme().map { it.uniqueName }
    }

    @After
    fun restoreEnabledIME() = runBlocking {
        fcitx.setCapFlags(CapabilityFlags.DefaultFlags)
        fcitx.reset()
        LearningRuntime.withFcitxContext {
            LearningRuntime.setInputRoleOnEngine(0)
            LearningNative.setFcitxSurroundingText("", 0, 0)
        }
        fcitx.setEnabledIme(enabledIme.toTypedArray())
    }

    @Test
    fun testWbx(): Unit = runBlocking {
        fcitx.setEnabledIme(arrayOf("wbx"))
        fcitx.activateIme("wbx")
        sendString("wqvb")
        val expected = "你好"
        fcitx.select(0)
        Assert.assertEquals(expected, receiveFirstCommitString().data.text)
        fcitx.reset()
    }

    @Test
    fun testPinyin(): Unit = runBlocking {
        fcitx.setEnabledIme(arrayOf("pinyin"))
        fcitx.activateIme("pinyin")
        sendString("nihaoshijie")
        val expected = "你好世界"
        val choices = fcitx.getCandidates(0, 10)
        val rank = choices.indexOfFirst { it.text == expected }
        Assert.assertTrue("Expected sentence must be in top two", rank in 0..1)
        // An exact homophone may win on a clean profile. Explicitly teach the
        // intended sentence and require the next input to rank it first.
        fcitx.select(rank)
        Assert.assertEquals(expected, receiveFirstCommitString().data.text)
        fcitx.reset()
        LearningRuntime.withFcitxContext { LearningNative.setFcitxSurroundingText("", 0, 0) }
        sendString("nihaoshijie")
        Assert.assertEquals(expected, fcitx.getCandidates(0, 1).first().text)
        fcitx.select(0)
        Assert.assertEquals(expected, receiveFirstCommitString().data.text)
        fcitx.reset()
    }

    @Test
    fun testInputPanelStatus(): Unit = runBlocking {
        fcitx.activateIme("pinyin")
        fcitx.reset()
        Timber.i("after first reset: ${fcitx.isEmpty()}")
        Assert.assertEquals(true, fcitx.isEmpty())
        fcitx.sendKey('a')
        Assert.assertTrue(fcitx.getCandidates(0, 5).isNotEmpty())
        Timber.i("after sending 'a': ${fcitx.isEmpty()}")
        Assert.assertEquals(false, fcitx.isEmpty())
        fcitx.reset()
        Assert.assertEquals(0, fcitx.getCandidates(0, 5).size)
        Timber.i("after second reset: ${fcitx.isEmpty()}")
        Assert.assertEquals(true, fcitx.isEmpty())
    }

    @Test
    fun personalTrigramAndPeerControls(): Unit = runBlocking {
        fcitx.activateIme("pinyin")
        LearningRuntime.withFcitxContext { LearningRuntime.setInputRoleOnEngine(2) }
        suspend fun dashboard() = org.json.JSONObject(LearningRuntime.getDashboardJson())
        suspend fun manage(action: String, arg1: String = "", arg2: String = "") =
            LearningRuntime.manageAction(action, arg1, arg2, 0f)
        suspend fun setSurrounding(text: String, cursor: Int, anchor: Int) {
            LearningRuntime.currentAppPackage = "test"
            LearningRuntime.withFcitxContext {
                LearningNative.setFcitxSurroundingText(text, cursor, anchor)
            }
        }
        suspend fun choose(input: String, word: String) {
            sendString(input)
            val rank = fcitx.getCandidates(0, 40).indexOfFirst { it.text == word }
            Assert.assertTrue("No candidate for $word", rank >= 0)
            fcitx.select(rank)
            Assert.assertEquals(word, receiveFirstCommitString().data.text)
        }
        // Distinct continuations must not compete in the trigram attribution check
        // when the same profile is exercised again after a process restart.
        suspend fun prefix(morning: Boolean) {
            fcitx.reset()
            setSurrounding("", 0, 0)
            choose("jintian", "今天")
            if (morning) choose("shangwu", "上午") else choose("xiawu", "下午")
        }
        repeat(3) {
            prefix(morning = true)
            choose("kaihui", "开会")
        }
        prefix(morning = true)
        val data = dashboard()
        val width = data.getJSONObject("userTwin").getInt("semanticDim")
        Assert.assertTrue(width in setOf(24, 64, 128))
        InstrumentationRegistry.getArguments().getString("mioSemanticDim")?.let {
            Assert.assertEquals(it.toInt(), width)
        }
        val reasons = data.getJSONObject("habits").getJSONArray("reasons")
        Assert.assertTrue(reasons.toString(), (0 until reasons.length()).any {
            val r = reasons.getJSONObject(it)
            r.getString("word") == "开会" && r.getInt("flags") and 256 != 0
        })
        Assert.assertTrue(fcitx.getCandidates(0, 3).any { it.text == "开会" })
        val app = data.getString("activeApp")
        Assert.assertTrue(app.isNotEmpty())
        try {
            Assert.assertTrue(manage("set_app_peer", app, "1"))
            val apps = dashboard().getJSONArray("appProfiles")
            Assert.assertTrue((0 until apps.length()).any {
                val p = apps.getJSONObject(it)
                p.getString("appId") == app && p.getBoolean("peer") &&
                    p.getBoolean("isolated") && p.getString("closestPeer").isEmpty()
            })
            Assert.assertTrue(manage("set_habit_option", "scenes", "1"))
            suspend fun technicalContext() {
                fcitx.reset()
                setSurrounding("", 0, 0)
                choose("daima", "代码")
                setSurrounding("代码", 2, 2)
            }
            repeat(3) {
                technicalContext()
                choose("xiangmu", "项目")
            }
            technicalContext()
            sendString("xm")
            val sceneReasons = dashboard().getJSONObject("habits").getJSONArray("reasons")
            Assert.assertTrue(sceneReasons.toString(), (0 until sceneReasons.length()).any {
                val r = sceneReasons.getJSONObject(it)
                r.getString("word") == "项目" && r.getInt("flags") and 1024 != 0
            })
            fcitx.reset()
            Assert.assertTrue(manage("set_habit_option", "variableOrder", "1"))
            suspend fun longPrefix() {
                prefix(morning = false)
                choose("women", "我们")
                choose("yiqi", "一起")
                choose("qu", "去")
            }
            repeat(3) {
                longPrefix()
                choose("kaihui", "开会")
            }
            longPrefix()
            val adaptive = dashboard().getJSONObject("habits")
            Assert.assertTrue(adaptive.getBoolean("variableOrder"))
            Assert.assertTrue(adaptive.getInt("orderBytes") in 1..5_000_000)
            val suggestions = adaptive.getJSONArray("reasons")
            Assert.assertTrue(suggestions.toString(), (0 until suggestions.length()).any {
                val r = suggestions.getJSONObject(it)
                r.getString("word") == "开会" && r.getInt("order") == 6 &&
                    r.getInt("flags") and 2048 != 0
            })
            fcitx.reset()
            Assert.assertTrue(manage("set_habit_option", "scenes", "0"))
            Assert.assertFalse(dashboard().getJSONObject("habits").getBoolean("scenes"))
            Assert.assertTrue(manage("set_habit_option", "trigrams", "0"))
            Assert.assertFalse(dashboard().getJSONObject("habits").getBoolean("trigrams"))
        } finally {
            manage("set_habit_option", "variableOrder", "0")
            manage("set_app_peer", app, "0")
            manage("set_habit_option", "scenes", "1")
            manage("set_habit_option", "trigrams", "1")
        }
    }

    @Test
    fun pinyinOpenerLearningHonorsSensitiveFields(): Unit = runBlocking {
        fcitx.activateIme("pinyin")
        LearningRuntime.withFcitxContext { LearningRuntime.setInputRoleOnEngine(2) }
        repeat(3) {
            fcitx.reset()
            LearningRuntime.withFcitxContext { LearningNative.setFcitxSurroundingText("", 0, 0) }
            sendString("nihao")
            val index = fcitx.getCandidates(0, 8).indexOfFirst { it.text == "你好" }
            Assert.assertTrue(index >= 0)
            fcitx.select(index)
            Assert.assertEquals("你好", receiveFirstCommitString().data.text)
        }
        suspend fun openers() = LearningRuntime.withFcitxContext { LearningRuntime.getZeroPrefixOpenersOnEngine(8) } ?: emptyArray()
        Assert.assertFalse("你好" in openers())
        fcitx.reset()
        Assert.assertTrue("你好" in openers())
        fcitx.setCapFlags(CapabilityFlags(CapabilityFlag.Sensitive.flag))
        Assert.assertTrue(openers().isEmpty())
        fcitx.setCapFlags(CapabilityFlags.DefaultFlags)
        Assert.assertTrue("你好" in openers())
    }

}
