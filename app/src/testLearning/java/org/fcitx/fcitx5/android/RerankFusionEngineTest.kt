/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.EditorEditTracker
import org.fcitx.fcitx5.android.input.candidates.rerank.InContextCopyBooster
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankCandidateFlags
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankFusionEngine
import org.fcitx.fcitx5.android.ui.main.learning.LearningDashboardData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RerankFusionEngineTest {

    @Test
    fun `pinned custom phrase is locked and never reordered`() {
        val texts = listOf("自定义置顶", "今天天气", "今天天齐")
        val spans = intArrayOf(4, 10, 10)
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINNED,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
        )
        val competing = RerankFusionEngine.selectCompetingIndices(
            texts = texts,
            spanLengths = spans,
            flags = flags,
            hasMeta = true,
            isPredict = false,
        )
        assertArrayEquals(intArrayOf(1, 2), competing)
    }

    @Test
    fun `span length mismatch excludes partial candidates from competing`() {
        val texts = listOf("今天", "金天", "近天")
        val spans = intArrayOf(7, 7, 5)
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
        )
        val competing = RerankFusionEngine.selectCompetingIndices(
            texts = texts,
            spanLengths = spans,
            flags = flags,
            hasMeta = true,
            isPredict = false,
        )
        assertArrayEquals(intArrayOf(0, 1), competing)
    }

    @Test
    fun `exact match is protected against non-preferred typo correction in copy-only mode`() {
        val texts = listOf("知道", "只到")
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.withUnigramSelfInfo(
                RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_CORRECTION,
                5.5f,
            ),
        )
        val out = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我之前提过只到这个词",
                texts = texts,
                baseScores = floatArrayOf(-4.0f, -4.2f),
                personalScores = floatArrayOf(0f, 0f),
                spanLengths = intArrayOf(6, 6),
                flags = flags,
                hasMeta = true,
                activeApp = "org.example.gamma",
                inputRole = 0,
                exactProtectMargin = 1.45f,
                isPredict = false,
                clipboardOverride = "",
            ),
        )
        val exactRes = out.result!!
        assertEquals(0, exactRes.order[0])
        assertFalse(exactRes.changedTop)
    }

    @Test
    fun `dashboard json parses slimmed schema and ignores legacy fields gracefully`() {
        val sample = """{
            "tick":42,
            "activeApp":"org.example.app",
            "resolvedActiveApp":"org.example.app",
            "activeAppMaturity":0.5,
            "activeInputRole":1,
            "activePosture":0,
            "stats":{"totalCommits":100,"top1Hits":88,"top1HitRate":0.88,"appProfileCount":1,"stagingPromoted":3,"postCommitUndos":2},
            "weights":{"corrToleranceBias":0.12,"globalRerankWeight":0.78},
            "appProfiles":[{
                "appId":"org.example.app",
                "commits":30,
                "isolated":true,
                "mergedTarget":"",
                "searchRatio":0.2,
                "sendRatio":0.8,
                "avgChars":4.5
            }]
        }"""
        val parsed = LearningDashboardData.parseOrEmpty(sample)
        assertEquals(42L, parsed.tick)
        assertEquals("org.example.app", parsed.activeApp)
        assertEquals(1, parsed.activeInputRole)
        assertEquals(100L, parsed.stats.totalCommits)
        assertEquals(0.88f, parsed.stats.top1HitRate, 1e-4f)
        assertEquals(3L, parsed.stats.stagingPromoted)
        assertEquals(2L, parsed.stats.postCommitUndos)
        assertEquals(0.12f, parsed.weights.corrToleranceBias, 1e-4f)
        assertEquals(1, parsed.appProfiles.size)
        assertEquals(30L, parsed.appProfiles[0].commits)
        assertTrue(parsed.appProfiles[0].isolated)
        assertTrue(parsed.appProfiles[0].predictionIsolated)
        val shared = sample.replace("\"isolated\":true", "\"isolated\":true,\"predictionIsolated\":false")
        assertFalse(LearningDashboardData.parseOrEmpty(shared).appProfiles.single().predictionIsolated)
    }

    @Test
    fun `single-character pinyin anchor is never displaced by two-character split candidate`() {
        val texts = listOf("先", "现", "西安", "线")
        val spans = intArrayOf(4, 4, 4, 4)
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
        )
        val competing = RerankFusionEngine.selectCompetingIndices(
            texts = texts,
            spanLengths = spans,
            flags = flags,
            hasMeta = true,
            isPredict = false,
        )
        assertArrayEquals(intArrayOf(0, 1, 3), competing)

        val reverseCompeting = RerankFusionEngine.selectCompetingIndices(
            texts = listOf("西安", "先", "西岸"),
            spanLengths = intArrayOf(4, 4, 4),
            flags = intArrayOf(
                RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
                RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
                RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            ),
            hasMeta = true,
            isPredict = false,
        )
        assertArrayEquals(intArrayOf(0, 2), reverseCompeting)
    }

    @Test
    fun `english spell candidate never hijacks chinese top-1 in copy-only mode without matching context`() {
        val texts = listOf("我的", "word", "沃德")
        val baseScores = floatArrayOf(-5.5f, -6.35f, -6.1f)
        val spans = intArrayOf(4, 4, 4)
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            RerankCandidateFlags.IS_SPELL,
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
        )
        val input = RerankFusionEngine.FusionInput(
            context = "今天天气真好这是",
            texts = texts,
            baseScores = baseScores,
            personalScores = FloatArray(3),
            spanLengths = spans,
            flags = flags,
            hasMeta = true,
            activeApp = "org.example.chat",
            inputRole = 2,
            exactProtectMargin = 1.45f,
            isPredict = false,
            clipboardOverride = "",
        )

        // Copy-only mode does not intervene at all when nothing matches context/clipboard
        val zeroOut = RerankFusionEngine.fuseCopyOnly(input)
        assertNull(zeroOut.result)
    }

    @Test
    fun `copy-only mode promotes distinctive tech term when present in conversation or clipboard`() {
        val texts = listOf("吉他", "GitHub")
        val baseScores = floatArrayOf(-6.0f, -6.85f)
        val spans = intArrayOf(6, 6)
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_CORRECTION,
            RerankCandidateFlags.IS_SPELL,
        )
        val input = RerankFusionEngine.FusionInput(
            context = "把这个代码推到",
            texts = texts,
            baseScores = baseScores,
            personalScores = FloatArray(2),
            spanLengths = spans,
            flags = flags,
            hasMeta = true,
            activeApp = "org.example.dev",
            inputRole = 2,
            exactProtectMargin = 1.45f,
            isPredict = false,
            softPriorContext = "我们在聊GitHub上的开源项目",
            clipboardOverride = "",
        )

        val out = RerankFusionEngine.fuseCopyOnly(input)
        val copyRes = out.result
        assertNotNull(copyRes)
        assertEquals(1, copyRes!!.order[0])
        assertTrue(copyRes.changedTop)
    }

    @Test
    fun `InContextCopyBooster uses ASCII boundaries, morphological distinctiveness, and continuous LM rarity without stopword lists`() {
        val boosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("wo", "do", "de", "he", "the", "and", "code", "GitHub"),
            competingIndices = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
            editorContext = "The quick brown fox and hello world window in vscode",
            softPriorContext = "我们在聊GitHub上的项目",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "",
        )
        for (i in 0..6) {
            assertEquals("Expected zero boost at index $i", 0f, boosts[i], 1e-6f)
        }
        assertTrue("Expected GitHub copy boost, got ${boosts[7]}", boosts[7] >= 0.8f)

        val standaloneBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("code"),
            competingIndices = intArrayOf(0),
            editorContext = "write code here",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "",
        )
        assertTrue("Expected modest standalone 'code' boost, got ${standaloneBoosts[0]}", standaloneBoosts[0] in 0.45f..0.70f)

        assertTrue(InContextCopyBooster.hasDistinctiveCaseOrSymbol("GitHub"))
        assertTrue(InContextCopyBooster.hasDistinctiveCaseOrSymbol("iOS"))
        assertTrue(InContextCopyBooster.hasDistinctiveCaseOrSymbol("API"))
        assertTrue(InContextCopyBooster.hasDistinctiveCaseOrSymbol("C++"))
        assertTrue(InContextCopyBooster.hasDistinctiveCaseOrSymbol("Qwen2.5"))
        assertFalse(InContextCopyBooster.hasDistinctiveCaseOrSymbol("The"))
        assertFalse(InContextCopyBooster.hasDistinctiveCaseOrSymbol("Please"))
        assertFalse(InContextCopyBooster.hasDistinctiveCaseOrSymbol("Hello"))

        val primed = InContextCopyBooster.extractEntitiesForPriming(
            "Please deploy Kubernetes and GitHub to iOS. Hello world.",
            isClipboard = false,
        )
        assertTrue(primed.contains("Kubernetes"))
        assertTrue(primed.contains("GitHub"))
        assertTrue(primed.contains("iOS"))
        assertFalse(primed.contains("Please"))
        assertFalse(primed.contains("Hello"))
        assertFalse(primed.contains("and"))

        val hanFlags = intArrayOf(
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN, 2.3f), // common ("我们")
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN, 4.5f), // domain ("集群")
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN, 7.8f), // OOV ("黑神话")
        )
        assertEquals(2.3f, RerankCandidateFlags.unigramSelfInfoOrNull(hanFlags[0])!!, 0.06f)
        assertEquals(7.8f, RerankCandidateFlags.unigramSelfInfoOrNull(hanFlags[2])!!, 0.06f)
        val hanBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("我们", "集群", "黑神话"),
            competingIndices = intArrayOf(0, 1, 2),
            editorContext = "",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "我们在集群上测试黑神话",
            flags = hanFlags,
        )
        assertEquals(0f, hanBoosts[0], 1e-6f)
        assertTrue("Expected moderate boost for domain word, got ${hanBoosts[1]}", hanBoosts[1] in 0.45f..0.90f)
        assertTrue("Expected strong boost for rare/OOV entity, got ${hanBoosts[2]}", hanBoosts[2] > hanBoosts[1])
    }

    @Test
    fun `prediction mode disables copy booster and skips copy-only pass`() {
        val predictCopy = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("可以", "微服务", "架构"),
            competingIndices = intArrayOf(0, 1, 2),
            editorContext = "刚才研究了微服务架构的问题，我觉得",
            softPriorContext = "微服务架构这个方案之前讨论过",
            isPredict = true,
            isSensitive = false,
            clipboardOverride = "微服务架构",
        )
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), predictCopy, 1e-6f)

        val predictInput = RerankFusionEngine.FusionInput(
            context = "刚才研究了微服务架构的问题，我觉得",
            texts = listOf("微服务", "可以"),
            baseScores = floatArrayOf(-2.4f, -2.5f),
            personalScores = floatArrayOf(0f, 0f),
            spanLengths = intArrayOf(0, 0),
            flags = intArrayOf(
                RerankCandidateFlags.IS_PREDICT or RerankCandidateFlags.HAS_REAL_PREDICT_SCORE or
                    RerankCandidateFlags.IS_EPHEMERAL,
                RerankCandidateFlags.IS_PREDICT or RerankCandidateFlags.HAS_REAL_PREDICT_SCORE,
            ),
            hasMeta = true,
            activeApp = "com.chat.test",
            inputRole = 2,
            exactProtectMargin = 1.0f,
            isPredict = true,
            softPriorContext = "微服务架构方案",
            clipboardOverride = "微服务",
        )
        assertNull(RerankFusionEngine.fuseCopyOnly(predictInput).result)
    }

    @Test
    fun `ConversationContextBuffer isolates apps, supports undo and forget, and skips sensitive fields`() {
        ConversationContextBuffer.clearAll()
        val t0 = 1_000_000L
        ConversationContextBuffer.appendCommit("com.chat.a", "我们在讨论微服务", isSensitive = false, nowMs = t0)
        ConversationContextBuffer.markMessageBoundary("com.chat.a", nowMs = t0 + 100L)
        ConversationContextBuffer.appendCommit("com.chat.b", "周末去爬山", isSensitive = false, nowMs = t0 + 200L)
        ConversationContextBuffer.markMessageBoundary("com.chat.b", nowMs = t0 + 300L)
        ConversationContextBuffer.appendCommit("com.chat.a", "秘密密码", isSensitive = true, nowMs = t0 + 400L)

        val priorA = ConversationContextBuffer.getSoftPriorContext("com.chat.a", "", isSensitive = false, nowMs = t0 + 500L)
        assertTrue(priorA.contains("微服务"))
        assertFalse(priorA.contains("爬山"))
        assertFalse(priorA.contains("秘密密码"))

        ConversationContextBuffer.forgetWord("微服务")
        val afterForget = ConversationContextBuffer.getSoftPriorContext("com.chat.a", "", isSensitive = false, nowMs = t0 + 600L)
        assertFalse(afterForget.contains("微服务"))

        ConversationContextBuffer.clearAll()
    }

    @Test
    fun `EditorEditTracker detects both Han and ASCII case replacements cleanly`() {
        val tracker = EditorEditTracker()
        // Backspace "一场" (2 Han chars) and replace with "异常"
        tracker.observe(before = "服务出现一场", selected = "", start = 6, end = 6)
        tracker.onBackspace(start = 6, end = 6, now = 1000L)
        tracker.onBackspace(start = 5, end = 5, now = 1200L)
        val hanPair = tracker.onCommit(start = 4, text = "异常", now = 1800L)
        assertEquals("一场" to "异常", hanPair)

        // Backspace "ios" and replace with "iOS"
        tracker.observe(before = "测试ios", selected = "", start = 5, end = 5)
        tracker.onBackspace(start = 5, end = 5, now = 2000L)
        tracker.onBackspace(start = 4, end = 4, now = 2100L)
        tracker.onBackspace(start = 3, end = 3, now = 2200L)
        val asciiPair = tracker.onCommit(start = 2, text = "iOS", now = 2600L)
        assertEquals("ios" to "iOS", asciiPair)

        // Pure punctuation replacement is ignored
        tracker.observe(before = "你好。", selected = "", start = 3, end = 3)
        tracker.onBackspace(start = 3, end = 3, now = 3000L)
        assertNull(tracker.onCommit(start = 2, text = "！", now = 3200L))
    }

    @Test
    fun `copy boost is damped when C++ personalScore is already high to prevent double stacking`() {
        val texts = listOf("黑神花", "黑神话")
        val flags = intArrayOf(
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT, 2.0f),
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT, 7.8f),
        )
        val noPersonalOut = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我想玩",
                texts = texts,
                baseScores = floatArrayOf(-4.0f, -4.5f),
                personalScores = floatArrayOf(0f, 0f),
                spanLengths = intArrayOf(9, 9),
                flags = flags,
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "推荐黑神话这个游戏",
            ),
        )
        val highPersonalOut = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我想玩",
                texts = texts,
                baseScores = floatArrayOf(-4.0f, -4.5f),
                personalScores = floatArrayOf(0f, 1.0f),
                spanLengths = intArrayOf(9, 9),
                flags = flags,
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "推荐黑神话这个游戏",
            ),
        )
        val rawCopy = noPersonalOut.trace!!.candidates.first { it.text == "黑神话" }.copyTerm
        val dampedCopy = highPersonalOut.trace!!.candidates.first { it.text == "黑神话" }.copyTerm
        assertTrue("Expected raw copy boost > 0.7f, got $rawCopy", rawCopy > 0.7f)
        assertTrue("Expected damped copy boost <= 0.35f when personalScore=1.0, got $dampedCopy", dampedCopy <= 0.351f)
    }

    @Test
    fun `EditorEditTracker keeps deletionStart across rapid backspaces with delayed onUpdateSelection`() {
        val tracker = EditorEditTracker()
        tracker.observe(before = "测试一场", selected = "", start = 4, end = 4)
        // Rapidly press backspace twice before delayed onUpdateSelection(3, 3) arrives
        tracker.onBackspace(start = 4, end = 4, now = 1000L)
        tracker.onBackspace(start = 3, end = 3, now = 1050L)
        // Host app delivers delayed intermediate cursor at 3
        tracker.observe(before = "测试一", selected = "", start = 3, end = 3)
        val replaced = tracker.onCommit(start = 2, text = "异常", now = 1500L)
        assertEquals("一场" to "异常", replaced)
    }

    @Test
    fun `RerankFusionEngine preserves exact protection and monosyllable Top-3 quota when local copyTerm is positive`() {
        val exactFlag = RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT
        val corrFlag = RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_CORRECTION
        val out = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我想要",
                texts = listOf("的", "得", "地", "了", "黑神话"),
                baseScores = floatArrayOf(-3.0f, -3.5f, -4.0f, -1.2f, -3.6f),
                personalScores = floatArrayOf(0f, 0f, 0f, 1.5f, 0f),
                spanLengths = intArrayOf(2, 2, 2, 2, 2),
                flags = intArrayOf(exactFlag, exactFlag, exactFlag, corrFlag, exactFlag),
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "黑神话真好玩",
            ),
        )
        // "黑神话" gets copyTerm > 0, while "了" (corrFlag, copyTerm == 0) must not
        // jump ahead of unboosted exact candidates "的", "得", "地".
        val orderTexts = (out.result?.order ?: IntArray(5) { it })
            .map { listOf("的", "得", "地", "了", "黑神话")[it] }
        val posDe = orderTexts.indexOf("的")
        val posDe2 = orderTexts.indexOf("得")
        val posDi = orderTexts.indexOf("地")
        val posLe = orderTexts.indexOf("了")
        assertTrue("Expected unboosted correction '了' to stay behind exact Top-3, order=$orderTexts", posLe > posDe && posLe > posDe2 && posLe > posDi)
    }

    @Test
    fun `InContextCopyBooster handles huge adversarial clipboard text quickly without regex backtracking`() {
        val adversarial = buildString {
            repeat(5000) { append("a@b.c@d.e") }
        }
        val t0 = System.nanoTime()
        InContextCopyBooster.onClipboardUpdated(adversarial, isSensitive = false)
        InContextCopyBooster.extractEntitiesForPriming(adversarial, isClipboard = true)
        val elapsedAdversarialMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("Expected bounded adversarial scan under 500ms, got ${elapsedAdversarialMs}ms", elapsedAdversarialMs < 500L)

        val hugeDoc = buildString {
            append("项目《黑神话》和 Kubernetes 架构 ")
            repeat(5000) { append("微服务架构性能测试，") }
        }
        val t1 = System.nanoTime()
        InContextCopyBooster.onClipboardUpdated(hugeDoc, isSensitive = false)
        val entities = InContextCopyBooster.extractEntitiesForPriming(hugeDoc, isClipboard = false)
        val elapsedDocMs = (System.nanoTime() - t1) / 1_000_000L
        assertTrue("Expected bounded huge-doc extraction under 500ms, got ${elapsedDocMs}ms", elapsedDocMs < 500L)
        assertTrue("Expected salient entity to still be extracted, got $entities", entities.contains("黑神话") && entities.contains("Kubernetes"))
    }

    @Test
    fun `snapshot ring preserves moved indices across overlapping fast-typing updates`() {
        // Keystroke N reorders index 1 to 0
        RerankFusionEngine.updateLastSnapshot(
            candidates = arrayOf("吉他", "GitHub"),
            order = intArrayOf(1, 0),
            changed = true,
        )
        // Keystroke N+1 starts immediately with different candidates and no change
        RerankFusionEngine.updateLastSnapshot(
            candidates = arrayOf("今天", "金天"),
            order = null,
            changed = false,
        )
        // Main thread rendering Keystroke N highlights only the promoted slot (0), not demoted slot (1).
        val movedN = RerankFusionEngine.getMovedIndices(
            arrayOf("GitHub", "吉他"),
        )
        assertEquals(setOf(0), movedN)
        // Keystroke N+1 correctly resolves to emptySet()
        val movedNext = RerankFusionEngine.getMovedIndices(
            arrayOf("今天", "金天"),
        )
        assertTrue(movedNext.isEmpty())
    }

    @Test
    fun `pinned slot 0 keeps changedTop false when lower slots swap`() {
        val texts = listOf("自定义置顶", "黑神花", "黑神话")
        val flags = intArrayOf(
            RerankCandidateFlags.IS_PINNED,
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT, 2.5f),
            RerankCandidateFlags.withUnigramSelfInfo(RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT, 7.8f),
        )
        val out = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我想玩",
                texts = texts,
                baseScores = floatArrayOf(0f, -4.0f, -4.5f),
                personalScores = floatArrayOf(0f, 0f, 0f),
                spanLengths = intArrayOf(9, 9, 9),
                flags = flags,
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "黑神话真好玩",
            ),
        )
        val res = out.result!!
        assertEquals(0, res.order[0])
        assertEquals(2, res.order[1])
        assertTrue(res.changed)
        assertFalse(res.changedTop)
    }

    @Test
    fun `dot-containing tech tokens like Qwen2_5 and Node_js are preserved in copy boost and priming`() {
        val primed = InContextCopyBooster.extractEntitiesForPriming(
            "我们在部署 Qwen2.5 和 Node.js 服务.",
            isClipboard = false,
        )
        assertTrue("Expected Qwen2.5 in $primed", primed.contains("Qwen2.5"))
        assertTrue("Expected Node.js in $primed", primed.contains("Node.js"))
        val competing = RerankFusionEngine.selectCompetingIndices(
            texts = listOf("请问", "Qwen2.5"),
            spanLengths = intArrayOf(7, 7),
            flags = intArrayOf(
                RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
                RerankCandidateFlags.IS_SPELL,
            ),
            hasMeta = true,
        )
        assertArrayEquals(intArrayOf(0, 1), competing)
    }

    @Test
    fun `pending job queue treats Space or commit job as barrier before next compose key`() {
        val t1 = RerankFusionEngine.enqueueQueuedJob(isComposeChar = true)
        val tSpace = RerankFusionEngine.enqueueQueuedJob(isComposeChar = false)
        val tNextWord = RerankFusionEngine.enqueueQueuedJob(isComposeChar = true)
        try {
            // t1 pops when it starts executing; next queued job is Space (barrier), NOT compose!
            RerankFusionEngine.releaseQueuedJob(t1)
            assertFalse(RerankFusionEngine.hasImmediateNextComposeJob())
            // Once Space pops, next queued job is tNextWord (compose)
            RerankFusionEngine.releaseQueuedJob(tSpace)
            assertTrue(RerankFusionEngine.hasImmediateNextComposeJob())
        } finally {
            RerankFusionEngine.releaseQueuedJob(t1)
            RerankFusionEngine.releaseQueuedJob(tSpace)
            RerankFusionEngine.releaseQueuedJob(tNextWord)
        }
    }

    @Test
    fun `multi-slot clipboard preserves earlier entity when OTP or URL is copied later`() {
        InContextCopyBooster.clearClipboard()
        try {
            val t0 = 5_000_000L
            InContextCopyBooster.onClipboardUpdated("推荐玩黑神话悟空", isSensitive = false, nowMs = t0)
            // Later copying an OTP SMS must NOT wipe the prior entity slot!
            InContextCopyBooster.onClipboardUpdated("您的验证码是 482910，5分钟内有效", isSensitive = false, nowMs = t0 + 10_000L)
            val active = InContextCopyBooster.getActiveClipboard(nowMs = t0 + 20_000L)
            assertTrue("Expected prior entity preserved after OTP clip, got '$active'", active.contains("黑神话"))
            // Explicit sensitive clipboard DOES clear everything
            InContextCopyBooster.onClipboardUpdated("secret", isSensitive = true, nowMs = t0 + 30_000L)
            assertEquals("", InContextCopyBooster.getActiveClipboard(nowMs = t0 + 35_000L))
        } finally {
            InContextCopyBooster.clearClipboard()
        }
    }

    @Test
    fun `sub-segment entity boost promotes multi-word sentence and respects right-side following context`() {
        val exactRare = RerankCandidateFlags.withUnigramSelfInfo(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            6.8f,
        )
        val exactCommon = RerankCandidateFlags.withUnigramSelfInfo(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            2.2f,
        )
        // Multi-word candidate "去玩黑神话" contains clipboard entity "黑神话"
        val subOut = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我今天",
                texts = listOf("去玩黑神花", "去玩黑神话"),
                baseScores = floatArrayOf(-5.0f, -5.4f),
                personalScores = floatArrayOf(0f, 0f),
                spanLengths = intArrayOf(14, 14),
                flags = intArrayOf(exactCommon, exactRare),
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "黑神话",
            ),
        )
        assertNotNull(subOut.result)
        assertEquals(1, subOut.result!!.order[0])

        // Right-side followingContext promotes entity during mid-sentence edit
        val followOut = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我准备把",
                followingContext = "先排查一遍再重启Kubernetes服务",
                texts = listOf("吉他", "Kubernetes"),
                baseScores = floatArrayOf(-5.0f, -5.5f),
                personalScores = floatArrayOf(0f, 0f),
                spanLengths = intArrayOf(10, 10),
                flags = intArrayOf(exactCommon, RerankCandidateFlags.IS_SPELL),
                hasMeta = true,
                activeApp = "com.dev.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "",
            ),
        )
        assertNotNull(followOut.result)
        assertEquals(1, followOut.result!!.order[0])
    }

    @Test
    fun `negative personalScore suppresses copy boost for recently rejected candidate`() {
        val rareFlag = RerankCandidateFlags.withUnigramSelfInfo(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            7.2f,
        )
        val out = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "我想要",
                texts = listOf("黑神花", "黑神话"),
                baseScores = floatArrayOf(-4.0f, -4.4f),
                personalScores = floatArrayOf(0f, -0.5f),
                spanLengths = intArrayOf(9, 9),
                flags = intArrayOf(rareFlag, rareFlag),
                hasMeta = true,
                activeApp = "com.chat.test",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "黑神话",
            ),
        )
        val order = out.result?.order ?: intArrayOf(0, 1)
        assertEquals(0, order[0])
    }

    @Test
    fun `getMovedIndices preserves promoted indices up to 24 when initial bulk batch is 16`() {
        val texts = Array(20) { i -> "词$i" }
        val order = IntArray(20) { it }
        // Promote candidate 19 -> 17 (beyond initial 16 bulk batch)
        order[17] = 19
        order[18] = 17
        order[19] = 18
        RerankFusionEngine.updateLastSnapshot(texts, order, changed = true)
        val first16 = Array(16) { i -> texts[order[i]] }
        val moved = RerankFusionEngine.getMovedIndices(first16)
        assertTrue("Expected promoted index 17 to be preserved, got $moved", 17 in moved)
    }

    @Test
    fun `pinned rank-0 keeps changedTop false and preserves accurate finalRank in trace`() {
        val rareFlag = RerankCandidateFlags.withUnigramSelfInfo(
            RerankCandidateFlags.IS_PINYIN or RerankCandidateFlags.IS_EXACT,
            7.0f,
        )
        val out = RerankFusionEngine.fuseCopyOnly(
            RerankFusionEngine.FusionInput(
                context = "准备测试",
                texts = listOf("置顶词", "普通词", "黑神话"),
                baseScores = floatArrayOf(0f, -4.0f, -4.4f),
                personalScores = floatArrayOf(0f, 0f, 0f),
                spanLengths = intArrayOf(9, 9, 9),
                flags = intArrayOf(RerankCandidateFlags.IS_PINNED, rareFlag, rareFlag),
                hasMeta = true,
                activeApp = "com.test.pin",
                inputRole = 2,
                exactProtectMargin = 1.45f,
                clipboardOverride = "黑神话",
            ),
        )
        assertNotNull(out.result)
        val res = out.result!!
        assertFalse("Pinned rank-0 must not mark changedTop=true", res.changedTop)
        assertEquals(0, res.order[0])
        assertEquals(2, res.order[1])
        val traceTop = out.trace!!.candidates.first()
        assertEquals("黑神话", traceTop.text)
        assertEquals(2, traceTop.origRank)
        assertEquals(1, traceTop.finalRank)
    }
}
