/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.ui.main.learning.LearningDashboardData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserTwinDashboardTest {

    @Test
    fun `dashboard JSON cleanly parses Mio-HBT userTwin payload`() {
        val sampleJson = """
            {
              "tick": 42,
              "userTwin": {
                "enabled": true,
                "totalCommits": 128,
                "activePersonaId": 2,
                "activePersonaBelief": 0.87,
                "semanticVocab": 184,
                "slotTemplates": 9,
                "exactProtectDelta": -0.11,
                "inferredGrip": 1,
                "inferredGripLabel": "右手单手",
                "gripConfidence": 0.81,
                "sessionDriftX": 0.22,
                "sessionDriftY": -0.04,
                "coartX": 0.06,
                "coartY": 0.01,
                "intraDtMean": 132.5,
                "channels": [
                  {"name":"persona","enabled":true,"trust":1.12,"trials":18,"wins":14,"hurts":1},
                  {"name":"topic","enabled":true,"trust":1.08,"trials":12,"wins":10,"hurts":1}
                ],
                "personas": [
                  {
                    "id": 2,
                    "belief": 0.87,
                    "commits": 64,
                    "style": "技术混排",
                    "peakTimeBand": "工作日上午",
                    "avgChars": 2.8,
                    "mixedRate": 0.34,
                    "cadenceMs": 145.0,
                    "topWords": ["接口","发版","回滚"],
                    "topApps": ["com.tencent.mm"]
                  }
                ],
                "phonologyRules": [
                  {"id":17,"label":"in→ing","errors":7.2,"opportunities":11.0,"rate":0.47,"distinctWords":4,"active":true}
                ],
                "activeTopics": [
                  {"word":"回滚","score":0.52}
                ],
                "phraseProposals": [
                  {"text":"好的收到我马上看","pinyin":"hao'de'shou'dao'wo'ma'shang'kan","hits":5,"distinctDays":3,"timeBandMask":6}
                ]
              }
            }
        """.trimIndent()

        val parsed = LearningDashboardData.parseOrEmpty(sampleJson)
        val twin = parsed.userTwin
        assertTrue(twin.enabled)
        assertEquals(2, twin.activePersonaId)
        assertEquals(184, twin.semanticVocab)
        assertEquals("右手单手", twin.inferredGripLabel)
        assertEquals(1, twin.personas.size)
        assertEquals("技术混排", twin.personas.first().style)
        assertEquals(listOf("接口", "发版", "回滚"), twin.personas.first().topWords)
        assertEquals(1, twin.phonologyRules.size)
        assertTrue(twin.phonologyRules.first().active)
        assertEquals("回滚", twin.activeTopics.first().word)
        assertEquals("好的收到我马上看", twin.phraseProposals.first().text)
    }

    @Test
    fun `dashboard JSON parses switches stageLoss persona customLabel pinned and blocked phonology`() {
        val sampleJson = """
            {
              "tick": 99,
              "switches": {"learning": true, "correction": false, "candidate": true, "backspace": false},
              "stageLoss": {"graph": 1, "trie": 2, "lattice": 3, "rerank": 4, "undo": 5},
              "userTwin": {
                "enabled": true,
                "personas": [
                  {"id": 1, "customLabel": "代码评审", "pinned": true, "belief": 0.91, "commits": 40, "style": "技术混排"}
                ],
                "phonologyRules": [
                  {"id": 27, "label": "hu→f", "errors": 5.0, "opportunities": 10.0, "rate": 0.35, "distinctWords": 3, "active": false, "blocked": true}
                ]
              }
            }
        """.trimIndent()
        val parsed = LearningDashboardData.parseOrEmpty(sampleJson)
        assertTrue(parsed.switches.learning)
        assertEquals(false, parsed.switches.correction)
        assertTrue(parsed.switches.candidate)
        assertEquals(false, parsed.switches.backspace)
        assertEquals(15L, parsed.stageLoss.total())
        assertEquals(3L, parsed.stageLoss.lattice)
        assertEquals(4L, parsed.stageLoss.rerank)
        assertEquals("代码评审", parsed.userTwin.personas.first().customLabel)
        assertTrue(parsed.userTwin.personas.first().pinned)
        assertTrue(parsed.userTwin.phonologyRules.first().blocked)
    }

    @Test
    fun `dashboard JSON parses contextual disambiguation rules and count`() {
        val sampleJson = """
            {
              "tick": 120,
              "stats": {
                "totalCommits": 60,
                "candidatePrefCount": 14,
                "contextPrefCount": 3
              },
              "contextPrefs": [
                {"prevWord": "找", "pinyin": "shi'jie", "word": "师姐", "score": 1.92},
                {"prevWord": "去", "pinyin": "shi'bo", "word": "世博", "score": 1.35}
              ]
            }
        """.trimIndent()
        val parsed = LearningDashboardData.parseOrEmpty(sampleJson)
        assertEquals(3, parsed.stats.contextPrefCount)
        assertEquals(2, parsed.contextPrefs.size)
        assertEquals("找", parsed.contextPrefs[0].prevWord)
        assertEquals("shi'jie", parsed.contextPrefs[0].pinyin)
        assertEquals("师姐", parsed.contextPrefs[0].word)
        assertTrue(parsed.contextPrefs[0].score > 1.5f)
    }
}
