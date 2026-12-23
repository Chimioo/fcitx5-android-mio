/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class AutoBackupExclusionTest {

    private val expectedPaths = listOf(
        "data/pinyin/user.living",
        "data/pinyin/user.living.bak",
        "data/pinyin/user.personal",
        "data/pinyin/user.personal.bak",
        "data/pinyin/user.history",
        "data/pinyin/user.history.bak",
        "data/pinyin/user.dict",
        "data/pinyin/user.dict.bak",
    )

    private val expectedDomains = listOf("external", "file")

    private fun resolveXml(relativeFromApp: String): File {
        val candidates = listOf(
            File(relativeFromApp),
            File("app", relativeFromApp),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Cannot locate $relativeFromApp from ${File(".").absolutePath}")
    }

    private fun collectExcludes(parent: Element): Set<Pair<String, String>> {
        val out = LinkedHashSet<Pair<String, String>>()
        val nodes = parent.getElementsByTagName("exclude")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.parentNode == parent) {
                out.add(el.getAttribute("domain") to el.getAttribute("path"))
            }
        }
        return out
    }

    @Test
    fun fullBackupContentExcludesAllPrivateLearningFiles() {
        val xml = resolveXml("src/main/res/xml/full_backup_content.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        val excludes = collectExcludes(doc.documentElement)
        for (domain in expectedDomains) {
            for (path in expectedPaths) {
                assertTrue(
                    "full_backup_content.xml missing exclude ($domain, $path)",
                    (domain to path) in excludes,
                )
            }
        }
    }

    @Test
    fun dataExtractionRulesExcludeAllPrivateLearningFilesFromCloudAndDeviceTransfer() {
        val xml = resolveXml("src/main/res/xml/data_extraction_rules.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        val root = doc.documentElement
        for (section in listOf("cloud-backup", "device-transfer")) {
            val sectionEl = root.getElementsByTagName(section).item(0) as? Element
                ?: error("Missing <$section> in data_extraction_rules.xml")
            val excludes = collectExcludes(sectionEl)
            for (domain in expectedDomains) {
                for (path in expectedPaths) {
                    assertTrue(
                        "data_extraction_rules.xml <$section> missing exclude ($domain, $path)",
                        (domain to path) in excludes,
                    )
                }
            }
        }
    }
}
