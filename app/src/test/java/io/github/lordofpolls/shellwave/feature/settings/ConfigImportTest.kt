package io.github.lordofpolls.shellwave.feature.settings

import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.KeyBarLayoutEntity
import io.github.lordofpolls.shellwave.core.db.entities.PortForwardEntity
import io.github.lordofpolls.shellwave.core.db.entities.ScriptEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.core.prefs.BellMode
import io.github.lordofpolls.shellwave.core.prefs.ColourTheme
import io.github.lordofpolls.shellwave.core.prefs.ReachabilityInterval
import io.github.lordofpolls.shellwave.core.prefs.ThemeMode
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.ansiColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ConfigImportTest {
    private val credential =
        CredentialEntity(
            id = 3,
            type = "PASSWORD",
            label = "nas login",
            keystoreAlias = "vault_biometric_windowed",
            secretIv = byteArrayOf(1, 2, 3),
            secretCiphertext = "SEALED-SECRET-MARKER".toByteArray(),
            passphraseIv = null,
            passphraseCiphertext = null,
            publicKeyText = "ssh-ed25519 AAAAC3Nz nas",
            createdAt = 1000,
        )

    private val jumpHost =
        HostEntity(
            id = 1,
            label = "bastion",
            hostname = "bastion.example",
            port = 22,
            username = "polls",
            credentialId = 3,
            lastConnectedAt = null,
            createdAt = 1000,
            allowLegacyAlgorithms = true,
        )

    private val host =
        jumpHost.copy(
            id = 2,
            label = "nas",
            hostname = "10.0.0.4",
            username = "root",
            lastConnectedAt = 2000,
            resilientSession = true,
            terminalProfileId = 7,
            colorSchemeId = 8,
            keyBarLayoutId = 9,
            proxyJumpHostId = 1,
            macAddress = "3c:22:fb:01:02:03",
        )

    private val forward =
        PortForwardEntity(
            id = 4,
            hostId = 2,
            type = "DYNAMIC",
            bindAddress = "127.0.0.1",
            bindPort = 1080,
            targetHost = null,
            targetPort = null,
            autoStart = true,
        )

    private val script =
        ScriptEntity(
            id = 5,
            name = "restart nginx",
            icon = "🚀",
            color = -16711936,
            targetHostId = 2,
            snippet = "sudo systemctl restart nginx",
            mode = "CAPTURE",
            disconnectAfter = true,
            paramsJson = "[]",
            confirmBeforeRun = true,
            createdAt = 1000,
            allowAutomation = true,
        )

    private val profile =
        TerminalProfileEntity(
            id = 7,
            name = "Default",
            fontFamily = "MONO",
            customFontUri = null,
            fontSizeSp = 13.5f,
            lineHeightMultiplier = 1.2f,
            cursorStyle = "BAR",
            cursorBlink = true,
            scrollbackLines = 4000,
        )

    private val scheme =
        ColorSchemeEntity(
            id = 8,
            name = "Solarized",
            isBuiltIn = false,
            background = -16777216,
            foreground = -1,
            cursor = -65536,
            selection = -8355712,
            ansiColorsCsv = List(16) { "#%06X".format(it) }.joinToString(","),
        )

    private val layout = KeyBarLayoutEntity(id = 9, name = "Vim", keysJson = "[]", rows = 2)

    private fun export(
        hosts: List<HostEntity> = listOf(jumpHost, host),
        credentials: List<CredentialEntity> = listOf(credential),
        settings: Map<String, Any?> =
            mapOf(
                "themeMode" to "DARK",
                "colourTheme" to "NOTHING",
                "exactSchemeColours" to true,
                "bellMode" to "SILENT",
                "remoteClipboard" to false,
                "hideScreenContents" to true,
                "fullWidthTerminal" to true,
                "hideKeyBarWithKeyboard" to true,
                "reachabilityEnabled" to true,
                "reachabilityInterval" to "FIVE_MINUTES",
                "reachabilityAllowsMetered" to false,
                "automationEnabled" to true,
                "widgetPinnedScriptIds" to listOf(5L),
                "quickSettingsTileScriptId" to 5L,
            ),
    ) = buildConfigExport(
        hosts = hosts,
        credentials = credentials,
        portForwards = listOf(forward),
        scripts = listOf(script),
        terminalProfiles = listOf(profile),
        colorSchemes = listOf(scheme),
        keyBarLayouts = listOf(layout),
        settings = settings,
        exportedAt = Instant.parse("2026-08-25T10:00:00Z"),
    )

    @Test
    fun readsBackEveryRowTheExportWrote() {
        val parsed = parseConfigImport(export())

        assertEquals(listOf(jumpHost, host), parsed.hosts)
        assertEquals(listOf(forward), parsed.portForwards)
        // `icon` is the one column the export drops, so it cannot survive the round trip.
        assertEquals(listOf(script.copy(icon = null)), parsed.scripts)
        assertEquals(listOf(profile), parsed.terminalProfiles)
        assertEquals(listOf(scheme), parsed.colorSchemes)
        assertEquals(listOf(layout), parsed.keyBarLayouts)
    }

    @Test
    fun aCredentialComesBackWithoutItsSealedColumns() {
        val imported = parseConfigImport(export()).credentials.single()

        assertEquals(3L, imported.id)
        assertEquals("PASSWORD", imported.type)
        assertEquals("nas login", imported.label)
        assertEquals("ssh-ed25519 AAAAC3Nz nas", imported.publicKeyText)
        assertNull(imported.keystoreAlias)
        assertNull(imported.secretIv)
        assertNull(imported.secretCiphertext)
    }

    @Test
    fun confirmEachSignatureSurvivesTheRoundTripAndIsOffInAnOlderFile() {
        val json = export(credentials = listOf(credential.copy(confirmEachSignature = true)))
        val notes = mutableListOf<String>()

        assertTrue(parseConfigImport(json).withoutImportedTrust(notes).credentials.single().confirmEachSignature)

        val old = JSONObject(json)
        old.getJSONArray("credentials").getJSONObject(0).remove("confirmEachSignature")
        assertEquals(false, parseConfigImport(old.toString()).credentials.single().confirmEachSignature)
    }

    @Test
    fun aHardwareKeyComesBackWithoutItsAlias() {
        val hardware = credential.copy(type = "HARDWARE_KEY", keystoreAlias = "ssh_hw_abc", secretIv = null, secretCiphertext = null)

        val imported = parseConfigImport(export(credentials = listOf(hardware))).credentials.single()

        assertEquals("HARDWARE_KEY", imported.type)
        assertEquals("ssh-ed25519 AAAAC3Nz nas", imported.publicKeyText)
        assertNull(imported.keystoreAlias)
    }

    @Test
    fun readsSettingsButNeverTurnsAutomationOn() {
        val settings = parseConfigImport(export()).settings

        assertEquals(ThemeMode.DARK, settings.themeMode)
        assertEquals(ColourTheme.NOTHING, settings.colourTheme)
        assertEquals(true, settings.exactSchemeColours)
        assertEquals(BellMode.SILENT, settings.bellMode)
        assertEquals(false, settings.remoteClipboard)
        assertEquals(true, settings.hideScreenContents)
        assertEquals(true, settings.fullWidthTerminal)
        assertEquals(true, settings.hideKeyBarWithKeyboard)
        assertEquals(ReachabilityInterval.FIVE_MINUTES, settings.reachabilityInterval)
        assertEquals(listOf(5L), settings.widgetPinnedScriptIds)
        assertEquals(5L, settings.quickSettingsTileScriptId)
        // Recorded so the summary can explain itself; ConfigImporter never applies it.
        assertEquals(true, settings.automationWasEnabled)
    }

    @Test
    fun anAbsentOrUnknownSettingLeavesTheDeviceAlone() {
        val settings =
            parseConfigImport(export(settings = mapOf("themeMode" to "MIDNIGHT"))).settings

        assertNull(settings.themeMode)
        assertNull(settings.bellMode)
        assertNull(settings.remoteClipboard)
        assertNull(settings.hideScreenContents)
        assertNull(settings.fullWidthTerminal)
        assertNull(settings.hideKeyBarWithKeyboard)
        assertNull(settings.quickSettingsTileScriptId)
        assertTrue(settings.widgetPinnedScriptIds.isEmpty())
    }

    @Test
    fun aLegacyBooleanDynamicColourFallsBackToSchematic() {
        val settings =
            parseConfigImport(export(settings = mapOf("dynamicColour" to false))).settings

        assertEquals(ColourTheme.SCHEMATIC, settings.colourTheme)
    }

    @Test
    fun refusesAnythingThatIsNotAnExport() {
        listOf("not json at all", "{}", """{"format":"something-else","version":1}""")
            .forEach { text ->
                val thrown =
                    assertThrows(IllegalArgumentException::class.java) { parseConfigImport(text) }
                assertTrue(text, thrown.message!!.isNotBlank())
            }
    }

    @Test
    fun refusesAFormatVersionThisBuildDoesNotKnow() {
        val newer =
            export().replace(
                "\"version\": $CONFIG_EXPORT_VERSION",
                "\"version\": ${CONFIG_EXPORT_VERSION + 1}",
            )

        val thrown =
            assertThrows(IllegalArgumentException::class.java) { parseConfigImport(newer) }
        assertTrue(thrown.message!!.contains("Update Shellwave"))
    }

    @Test
    fun refusesRowsThatWouldBreakTheAppNamingThem() {
        val sixteen = scheme.ansiColorsCsv
        fun refused(part: String, text: String) {
            val thrown = assertThrows(IllegalArgumentException::class.java) { parseConfigImport(text) }
            assertTrue(thrown.message, thrown.message!!.contains(part))
        }

        refused("Solarized", export().replace(sixteen, "#000000,#ffffff"))
        refused("Solarized", export().replace(sixteen, sixteen.replace("#000000", "black")))
        refused("Solarized", export().replace(sixteen, "$sixteen,oops"))
        refused("nas login", export(credentials = listOf(credential.copy(type = "MAGIC"))))
        refused("nas", export(hosts = listOf(host.copy(port = 0))))
        refused("nas", export(hosts = listOf(host.copy(port = 65536))))
        listOf("a b", "a,b", "*.example", "a?", "!a", "a|b", "a\u0007b", " ").forEach {
            refused("nas", export(hosts = listOf(host.copy(hostname = it))))
        }
    }

    @Test
    fun aMalformedStoredSchemeFallsBackToTheDefaultColours() {
        listOf("", "#000000", "nonsense", "${scheme.ansiColorsCsv},#000000").forEach {
            assertArrayEquals(DEFAULT_COLOR_SCHEME.ansiColors(), scheme.copy(ansiColorsCsv = it).ansiColors())
        }
    }

    @Test
    fun importedTunnelsAndScriptsArriveUntrusted() {
        val notes = mutableListOf<String>()
        val parsed = parseConfigImport(export()).copy(portForwards = listOf(forward.copy(bindAddress = "0.0.0.0")))

        val safe = parsed.withoutImportedTrust(notes)

        assertEquals(listOf(forward.copy(bindAddress = null, autoStart = false)), safe.portForwards)
        assertEquals(false, safe.scripts.single().allowAutomation)
        assertEquals(3, notes.size)
    }

    @Test
    fun theNotesDescribeWhatActuallyChanged() {
        val notes = mutableListOf<String>()
        val remote = forward.copy(type = "REMOTE", bindAddress = "0.0.0.0", autoStart = false)

        parseConfigImport(export()).copy(portForwards = listOf(remote)).withoutImportedTrust(notes)

        assertTrue(notes[0], "from the server itself" in notes[0])
        assertTrue(notes[1], "\"Let other apps run this script\"" in notes[1])
    }

    @Test
    fun anExistingTileChoiceIsKept() {
        val notes = mutableListOf<String>()

        assertEquals(5L, tileScriptToSet(current = null, imported = 5, notes = notes))
        assertTrue(notes.isEmpty())
        assertNull(tileScriptToSet(current = 2, imported = 5, notes = notes))
        assertEquals(1, notes.size)
    }

    @Test
    fun theCredentialNotesMatchWhatTheFileHeld() {
        val password = credential
        val hardware = credential.copy(type = "HARDWARE_KEY")

        val hardwareOnly = credentialNotes(listOf(hardware, hardware)).single()
        assertTrue(hardwareOnly, hardwareOnly.startsWith("2 hardware keys were lost. Replace them on the Keys screen"))
        assertTrue("enter its secret" in credentialNotes(listOf(password)).single())
        assertFalse("private key" in credentialNotes(listOf(password)).single())
        assertTrue("only needs entering once" in credentialNotes(listOf(credential.copy(type = "PRIVATE_KEY"))).single())
        assertEquals(2, credentialNotes(listOf(password, hardware)).size)
        assertTrue(credentialNotes(listOf(credential.copy(type = "KEYBOARD_INTERACTIVE"))).isEmpty())
    }

    @Test
    fun summaryCountsReadAsProse() {
        val summary =
            ConfigImportSummary(hosts = 2, credentials = 1, keyBarLayouts = 3, notes = listOf("a note"))

        assertEquals(
            listOf("Imported 2 hosts, 1 credential, 3 key bar layouts.", "a note"),
            summary.lines(),
        )
        assertEquals(listOf("That file held nothing to import."), ConfigImportSummary().lines())
    }

    private class FakeTerminalProfileDao(vararg seeded: TerminalProfileEntity) : TerminalProfileDao {
        val rows = seeded.associateBy { it.id }.toMutableMap()
        var nextId = 100L

        override suspend fun getAll(): List<TerminalProfileEntity> = rows.values.toList()

        override suspend fun getDefault(): TerminalProfileEntity? = rows.minByOrNull { it.key }?.value

        override fun observeDefault(): Flow<TerminalProfileEntity?> = TODO()

        override suspend fun getById(id: Long): TerminalProfileEntity? = rows[id]

        override suspend fun insert(profile: TerminalProfileEntity): Long {
            val id = nextId++
            rows[id] = profile.copy(id = id)
            return id
        }

        override suspend fun update(profile: TerminalProfileEntity) {
            rows[profile.id] = profile
        }

        override suspend fun delete(profile: TerminalProfileEntity) = TODO()

        override suspend fun hostIdsUsing(profileId: Long): List<Long> = TODO()

        override suspend fun setHostProfile(hostId: Long, profileId: Long) = TODO()
    }

    @Test
    fun theFilesDefaultProfileReplacesTheDevicesDefaultInPlace() {
        val existingDefault = profile.copy(id = 1, name = "Existing", fontSizeSp = 10f)
        val hostOverride = profile.copy(id = 2, name = "Override")
        val dao = FakeTerminalProfileDao(existingDefault, hostOverride)
        val imported = listOf(profile.copy(id = 42, name = "Imported override"), profile.copy(id = 7))

        val idMap = runBlocking { importTerminalProfiles(imported, dao) }

        assertEquals(profile.copy(id = 1), dao.rows[1])
        assertEquals(hostOverride, dao.rows[2])
        assertEquals(1L, idMap[7])
        assertEquals("Imported override", dao.rows[idMap.getValue(42)]!!.name)
        assertEquals(3, dao.rows.size)
    }

    @Test
    fun onAnEmptyTableTheFilesDefaultIsInsertedFirst() {
        val dao = FakeTerminalProfileDao()

        val idMap = runBlocking { importTerminalProfiles(listOf(profile.copy(id = 42), profile.copy(id = 7)), dao) }

        assertEquals(setOf(7L, 42L), idMap.keys)
        assertTrue(idMap.getValue(7) < idMap.getValue(42))
    }
}
